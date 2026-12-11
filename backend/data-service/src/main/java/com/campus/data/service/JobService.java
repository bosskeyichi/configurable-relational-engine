package com.campus.data.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.campus.common.api.ErrorCode;
import com.campus.common.api.PageResult;
import com.campus.common.exception.BizException;
import com.campus.data.dto.JobVO;
import com.campus.data.dto.TriggerResultVO;
import com.campus.data.entity.LakeJob;
import com.campus.data.mapper.LakeJobMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.campus.data.config.LakeTriggerProperties;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 湖仓作业查询与手动触发（API 契约 §3.2 / §3.3）。
 *
 * <p>触发走外部进程（spark-submit / flink run），本服务不内嵌计算引擎：
 * 湖仓作业的代码与依赖都在 spark/、flink/ 目录，重复一份到 Java 进程里只会分叉。
 *
 * <p>并发控制：同一 jobName 在 lake_job 里已有 RUNNING 记录时拒绝（40005），
 * 避免 Spark 并发写同一张 Hudi 表；进程级的「已提交未落库」窗口用内存 set 补位。
 */
@Service
public class JobService {

    private static final Logger log = LoggerFactory.getLogger(JobService.class);
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final LakeJobMapper lakeJobMapper;
    private final Map<String, Process> running = new ConcurrentHashMap<>();

    private final LakeTriggerProperties triggerProperties;

    public JobService(LakeJobMapper lakeJobMapper, LakeTriggerProperties triggerProperties) {
        this.lakeJobMapper = lakeJobMapper;
        this.triggerProperties = triggerProperties;
    }

    public PageResult<JobVO> listJobs(Integer page, Integer size, String jobType, String status) {
        Page<LakeJob> p = new Page<>(page == null ? 1 : page, size == null ? 20 : size);
        LambdaQueryWrapper<LakeJob> qw = new LambdaQueryWrapper<>();
        if (jobType != null && !jobType.isBlank()) {
            qw.eq(LakeJob::getJobType, jobType.toUpperCase());
        }
        if (status != null && !status.isBlank()) {
            qw.eq(LakeJob::getStatus, status.toUpperCase());
        }
        qw.orderByDesc(LakeJob::getId);
        IPage<LakeJob> result = lakeJobMapper.selectPage(p, qw);
        List<JobVO> records = result.getRecords().stream().map(JobVO::from).toList();
        return PageResult.of(records, result.getTotal(), result.getCurrent(), result.getSize());
    }

    public TriggerResultVO trigger(String jobName, LocalDate bizDate) {
        if (!triggerProperties.isEnabled()) {
            throw new BizException(ErrorCode.DOWNSTREAM_UNAVAILABLE,
                    "作业触发未启用（campus.lake.trigger.enabled=false）：请在装有 Spark/Flink 的机器上执行，"
                            + "或用 spark/bin/reprocess.sh 补跑");
        }
        String template = triggerProperties.getCommands().get(jobName);
        if (template == null || template.isBlank()) {
            throw new BizException(ErrorCode.PARAM_INVALID, "未知作业：" + jobName);
        }
        if (isRunning(jobName)) {
            throw new BizException(ErrorCode.STATE_CONFLICT, "同名作业正在运行：" + jobName);
        }

        LocalDate date = bizDate == null ? LocalDate.now() : bizDate;
        String jobId = jobName + "-" + date.format(DateTimeFormatter.BASIC_ISO_DATE);
        String command = template.replace("{bizDate}", date.toString());

        LakeJob job = new LakeJob();
        job.setJobName(jobName);
        job.setJobType(jobName.toLowerCase().contains("cdc") ? "FLINK" : "SPARK");
        job.setBizDate(date);
        job.setStatus("RUNNING");
        job.setStartAt(LocalDateTime.now());
        job.setRetryCount(0);
        lakeJobMapper.insert(job);

        try {
            startProcess(job, command);
        } catch (IOException e) {
            job.setStatus("FAILED");
            job.setEndAt(LocalDateTime.now());
            job.setError("进程启动失败：" + e.getMessage());
            lakeJobMapper.updateById(job);
            throw new BizException(ErrorCode.DOWNSTREAM_UNAVAILABLE, "作业进程启动失败，见 lake_job.error");
        }
        return new TriggerResultVO(jobId, true, null);
    }

    public boolean isRunning(String jobName) {
        Process p = running.get(jobName);
        if (p != null && p.isAlive()) {
            return true;
        }
        Long count = lakeJobMapper.selectCount(new LambdaQueryWrapper<LakeJob>()
                .eq(LakeJob::getJobName, jobName)
                .eq(LakeJob::getStatus, "RUNNING"));
        return count != null && count > 0;
    }

    /** 进程回调里只做 lake_job 写回，不抛异常——异步线程抛出去没人接。 */
    private void startProcess(LakeJob job, String command) throws IOException {
        File dir = new File(triggerProperties.getLogDir());
        if (!dir.exists() && !dir.mkdirs()) {
            log.warn("作业日志目录创建失败：{}", dir.getAbsolutePath());
        }
        File logFile = new File(dir, job.getJobName() + "-" + LocalDateTime.now().format(TS) + ".log");
        ProcessBuilder pb = new ProcessBuilder(shellCommand(command));
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.appendTo(logFile));
        Process process = pb.start();
        running.put(job.getJobName(), process);

        Thread watcher = new Thread(() -> {
            try {
                boolean finished = process.waitFor(triggerProperties.getTimeoutMinutes(),
                        java.util.concurrent.TimeUnit.MINUTES);
                if (!finished) {
                    process.destroyForcibly();
                    job.setStatus("FAILED");
                    job.setError("超时 " + triggerProperties.getTimeoutMinutes() + " 分钟，已强制终止");
                } else if (process.exitValue() == 0) {
                    job.setStatus("SUCCESS");
                } else {
                    job.setStatus("FAILED");
                    job.setError("退出码 " + process.exitValue() + "，详见日志 " + logFile.getName());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                job.setStatus("FAILED");
                job.setError("看门狗被中断");
            } finally {
                running.remove(job.getJobName());
                job.setEndAt(LocalDateTime.now());
                if (job.getStartAt() != null) {
                    job.setDurationMs((int) java.time.Duration.between(job.getStartAt(), job.getEndAt()).toMillis());
                }
                lakeJobMapper.updateById(job);
            }
        }, "lake-job-watchdog-" + job.getId());
        watcher.setDaemon(true);
        watcher.start();
    }

    private String[] shellCommand(String command) {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return windows ? new String[]{"cmd", "/c", command} : new String[]{"sh", "-c", command};
    }
}
