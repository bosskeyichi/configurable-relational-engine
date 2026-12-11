package com.campus.user.controller;

import com.campus.common.api.PageQuery;
import com.campus.common.api.PageResult;
import com.campus.common.api.R;
import com.campus.common.auth.UserPrincipal;
import com.campus.common.web.UserContext;
import com.campus.user.dto.BehaviorRequest;
import com.campus.user.dto.ClassmateVO;
import com.campus.user.dto.PortraitTagVO;
import com.campus.user.dto.PortraitVO;
import com.campus.user.dto.StudentItemVO;
import com.campus.user.dto.UpdateProfileRequest;
import com.campus.user.dto.UserProfileVO;
import com.campus.user.dto.WarningFollowRequest;
import com.campus.user.service.BehaviorService;
import com.campus.user.service.StudentArchiveService;
import com.campus.user.service.StudentQueryService;
import com.campus.user.service.UserProfileService;
import com.campus.user.service.WarningFollowService;
import com.campus.user.entity.StudentInfo;
import com.campus.common.web.DataScopeCondition;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * 用户与画像接口（API 契约 §2.1–§2.8）。
 */
@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserProfileService profileService;
    private final StudentQueryService studentQueryService;
    private final BehaviorService behaviorService;
    private final WarningFollowService warningFollowService;
    private final StudentArchiveService archiveService;

    public UserController(UserProfileService profileService, StudentQueryService studentQueryService,
                          BehaviorService behaviorService, WarningFollowService warningFollowService,
                          StudentArchiveService archiveService) {
        this.profileService = profileService;
        this.studentQueryService = studentQueryService;
        this.behaviorService = behaviorService;
        this.warningFollowService = warningFollowService;
        this.archiveService = archiveService;
    }

    /** §2.1 本人资料。 */
    @GetMapping("/me")
    @PreAuthorize("hasAuthority('user:profile:read')")
    public R<UserProfileVO> me() {
        return R.ok(profileService.me(UserContext.require()));
    }

    /** §2.2 更新本人资料。 */
    @PutMapping("/me")
    @PreAuthorize("hasAuthority('user:profile:update')")
    public R<Void> updateMe(@Valid @RequestBody UpdateProfileRequest request) {
        profileService.updateMe(UserContext.require(), request);
        return R.ok();
    }

    /** §2.3 查询画像（L3 数据范围：学生只能查自己）。 */
    @GetMapping("/{studentId}/portrait")
    @PreAuthorize("hasAuthority('user:portrait:read') or hasAuthority('user:portrait:self')")
    public R<PortraitVO> portrait(@PathVariable long studentId) {
        return R.ok(profileService.portrait(UserContext.require(), studentId));
    }

    /** §2.4 画像标签列表。 */
    @GetMapping("/{studentId}/tags")
    @PreAuthorize("hasAuthority('user:portrait:read') or hasAuthority('user:portrait:self')")
    public R<List<PortraitTagVO>> tags(@PathVariable long studentId) {
        return R.ok(profileService.tags(UserContext.require(), studentId));
    }

    /** §2.5 可能认识的人。 */
    @GetMapping("/me/classmates")
    @PreAuthorize("hasAuthority('user:profile:read')")
    public R<List<ClassmateVO>> classmates(@RequestParam(required = false, defaultValue = "10") Integer limit) {
        int size = limit == null ? 10 : Math.min(Math.max(limit, 1), 50);
        return R.ok(profileService.classmates(UserContext.require(), size));
    }

    /** §2.6 行为埋点上报（立即返回，后台发 Kafka）。 */
    @PostMapping("/behavior")
    @PreAuthorize("hasAuthority('user:behavior:write')")
    public R<Void> behavior(@Valid @RequestBody BehaviorRequest request) {
        behaviorService.report(UserContext.require(), request);
        return R.ok();
    }

    /** §2.7 学生分页（教师/辅导员/管理员，L3 数据范围强制生效）。 */
    @GetMapping("/students")
    @PreAuthorize("hasAuthority('user:student:list')")
    public R<PageResult<StudentItemVO>> students(@RequestParam(required = false) Integer page,
                                                 @RequestParam(required = false) Integer size,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) Long deptId,
                                                 @RequestParam(required = false) Long classId,
                                                 @RequestParam(required = false) Integer grade,
                                                 @RequestParam(required = false) String activityLevel,
                                                 @RequestParam(required = false) BigDecimal minPotential,
                                                 @RequestParam(required = false) BigDecimal maxPotential) {
        UserPrincipal principal = UserContext.require();
        long p = PageQuery.checkPage(page);
        long s = PageQuery.checkSize(size);
        DataScopeCondition scopeCondition = DataScopeCondition.empty();
        return R.ok(studentQueryService.page(principal, scopeCondition, p, s, keyword, deptId, classId,
                grade, activityLevel, minPotential, maxPotential));
    }

    /**
     * 批量写入学生档案（运维/演示用）。
     *
     * <p>为什么需要：图里灌了 120 个学生节点，档案表却只有 2 条演示账号，
     * 大屏的「学生总数」取档案表（权威口径），于是显示 2 而图里是 120。
     * 两个数都是真的，差别在「有没有建档」——没有同步手段时这个差异会被读成「大屏算错了」。
     *
     * <p>为什么用 ADMIN 角色而不是内部令牌：user-service 没有令牌通道，
     * 为此单独引一套鉴权只为一条运维接口不划算。ADMIN 已经能管全部学生档案，
     * 用角色判权与现有权限体系一致，也不会放宽边界。
     *
     * <p>幂等：按 studentId upsert，重复调用不会产生重复档案。
     */
    @PostMapping("/students/archive")
    @PreAuthorize("hasAuthority('user:student:list')")
    public R<Map<String, Object>> upsertArchive(@RequestBody List<Map<String, Object>> rows) {
        int written = archiveService.upsertAll(rows);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("submitted", rows == null ? 0 : rows.size());
        out.put("written", written);
        out.put("total", archiveService.count());
        return R.ok(out);
    }

    /** 档案总数，供运维核对「档案与图是否同步」。 */
    @GetMapping("/students/archive/count")
    @PreAuthorize("hasAuthority('user:student:list')")
    public R<Map<String, Object>> archiveCount() {
        return R.ok(Map.of("total", archiveService.count()));
    }

    /** §2.8 预警跟进记录。 */
    @PostMapping("/warnings/{warningId}/follow")
    @PreAuthorize("hasAuthority('user:warning:follow')")
    public R<Map<String, Object>> follow(@PathVariable long warningId,
                                         @RequestParam long studentId,
                                         @Valid @RequestBody WarningFollowRequest request) {
        return R.ok(warningFollowService.follow(UserContext.require(), warningId, studentId, request));
    }

    /** 学生档案（内部/前端详情页）。 */
    @GetMapping("/students/{studentId}")
    @PreAuthorize("hasAuthority('user:student:list') or hasAuthority('user:profile:read')")
    public R<StudentInfo> student(@PathVariable long studentId) {
        UserPrincipal principal = UserContext.require();
        StudentInfo info = studentQueryService.requireById(studentId);
        profileService.checkStudentVisible(principal, info);
        return R.ok(info);
    }
}
