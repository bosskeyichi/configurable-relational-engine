package com.campus.auth.support;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.campus.auth.entity.SysUser;
import com.campus.auth.mapper.SysUserMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.ApplicationArguments;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 演示账号口令播种：启动时按环境变量重算 BCrypt 摘要并覆盖库里的值。
 *
 * <h3>为什么不在 SQL 里写摘要</h3>
 * 摘要写进 SQL 等于把口令固化成一个仓库里的常量：换口令要改 SQL、改完还要重新灌库，
 * 而「每场景独立口令」要求同一份 schema 能在不同环境配不同口令。
 * 由环境变量在启动时算摘要，schema 里就只剩占位值，明文与摘要都不进仓库。
 *
 * <h3>缺变量时的行为</h3>
 * 不覆盖、不报错，只记一条 warn 并列出缺哪些变量名（不记值）。
 * 启动即失败会让「没配演示口令」这种非生产问题挡住整个认证服务，
 * 而正确的表现是：账号还在，但口令保持上一次的值，登录失败由 20006 如实告知。
 */
@Component
public class DemoAccountSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoAccountSeeder.class);

    /**
     * 账号 → 口令环境变量名。
     *
     * <p>为什么按账号硬绑定而不是按场景遍历：企业员工与医院医护共用一个角色码，
     * 场景由 scene_id 决定，靠角色推不出该用哪个变量。
     */
    private static final Map<String, String> PASSWORD_ENV = new LinkedHashMap<>();

    static {
        PASSWORD_ENV.put("20210001", "DEMO_PWD_CAMPUS");
        PASSWORD_ENV.put("1001", "DEMO_PWD_ENTERPRISE");
        PASSWORD_ENV.put("7001", "DEMO_PWD_HOSPITAL");
        PASSWORD_ENV.put("admin", "DEMO_PWD_ADMIN");
    }

    private final SysUserMapper userMapper;
    private final PasswordEncoder passwordEncoder;

    public DemoAccountSeeder(SysUserMapper userMapper, PasswordEncoder passwordEncoder) {
        this.userMapper = userMapper;
        this.passwordEncoder = passwordEncoder;
    }

    @Override
    public void run(ApplicationArguments args) {
        int updated = 0;
        int missing = 0;
        for (Map.Entry<String, String> entry : PASSWORD_ENV.entrySet()) {
            String account = entry.getKey();
            String envName = entry.getValue();
            String plain = System.getenv(envName);
            if (plain == null || plain.isBlank()) {
                missing++;
                continue;
            }
            SysUser user = userMapper.selectOne(Wrappers.<SysUser>lambdaQuery()
                    .eq(SysUser::getAccount, account)
                    .last("LIMIT 1"));
            if (user == null) {
                // 账号不存在是种子没灌，不是口令问题；如实记下账号名便于排查
                log.warn("演示账号 {} 不在库里，跳过口令播种", account);
                continue;
            }
            String encoded = passwordEncoder.encode(plain);
            if (passwordEncoder.matches(plain, user.getPassword())) {
                // 已经是这个口令：不重写，避免每次启动都改动 updated_at
                continue;
            }
            user.setPassword(encoded);
            userMapper.updateById(user);
            updated++;
        }
        if (missing > 0) {
            log.warn("演示口令未注入 {} 个环境变量（{}），对应账号保持原口令",
                    missing, String.join("/", PASSWORD_ENV.values()));
        }
        if (updated > 0) {
            log.info("演示口令已按环境变量重算并覆盖 {} 个账号", updated);
        }
    }
}
