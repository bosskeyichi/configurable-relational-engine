package com.campus.user.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.common.api.ErrorCode;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.exception.BizException;
import com.campus.user.dto.WarningFollowRequest;
import com.campus.user.entity.StudentInfo;
import com.campus.user.entity.WarningFollowUp;
import com.campus.user.mapper.StudentInfoMapper;
import com.campus.user.mapper.WarningFollowUpMapper;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 预警跟进记录（API 契约 §2.8）。预警本体归 realtime-service，这里只落跟进记录。
 */
@Service
public class WarningFollowService {

    private final WarningFollowUpMapper followUpMapper;
    private final StudentInfoMapper studentInfoMapper;

    public WarningFollowService(WarningFollowUpMapper followUpMapper, StudentInfoMapper studentInfoMapper) {
        this.followUpMapper = followUpMapper;
        this.studentInfoMapper = studentInfoMapper;
    }

    /**
     * 新建跟进记录。辅导员只能跟进本班学生（L3，失败 403/30002）。
     */
    public Map<String, Object> follow(UserPrincipal principal, long warningId, long studentId,
                                      WarningFollowRequest request) {
        StudentInfo info = studentInfoMapper.selectById(studentId);
        if (info == null) {
            throw new BizException(ErrorCode.STUDENT_NOT_FOUND);
        }
        com.campus.common.web.DataScopeGuard.checkStudent(principal, studentId, info.getClassId(), null);

        Long exists = followUpMapper.selectCount(Wrappers.<WarningFollowUp>lambdaQuery()
                .eq(WarningFollowUp::getWarningId, warningId));
        if (exists != null && exists > 0 && request.getRemark() == null) {
            throw new BizException(ErrorCode.STATE_CONFLICT);
        }

        WarningFollowUp entity = new WarningFollowUp();
        entity.setWarningId(warningId);
        entity.setStudentId(studentId);
        entity.setCounselorId(principal.getUserId());
        entity.setRemark(request.getRemark());
        entity.setNextFollowAt(request.getNextFollowAt());
        entity.setCreatedAt(LocalDateTime.now());
        followUpMapper.insert(entity);
        return Map.of("followUpId", entity.getId());
    }
}
