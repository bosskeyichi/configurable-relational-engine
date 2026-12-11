package com.campus.graph.controller;

import com.campus.graph.common.BizException;
import com.campus.graph.common.ErrorCode;
import com.campus.graph.common.R;
import com.campus.graph.domain.RecommendItem;
import com.campus.graph.dto.ClubRecommendVO;
import com.campus.graph.dto.CourseRecommendVO;
import com.campus.graph.service.GraphRecommendService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * 基于图算法的推荐接口（docs/API契约.md §4.5 / §4.6）。
 *
 * <p>出参字段与契约逐字对齐：§4.5 是 {@code {courseId, courseName, score, reason}}，
 * §4.6「参数同上，出参结构同 4.5」。
 *
 * <p>{@code studentId} 可空：空则取网关透传的 X-User-Id（§0.4 数据范围由网关保证）。
 */
@RestController
@RequestMapping("/api/graph/recommend")
public class RecommendController {

    private final GraphRecommendService recommendService;

    public RecommendController(GraphRecommendService recommendService) {
        this.recommendService = recommendService;
    }

    /** §4.5 图推荐 · 课程 */
    @GetMapping("/courses")
    public R<List<CourseRecommendVO>> courses(
            @RequestParam(required = false) String studentId,
            @RequestParam(required = false) Integer top,
            @RequestHeader(value = "X-User-Id", required = false) String headerUserId) {
        String sid = resolve(studentId, headerUserId);
        List<CourseRecommendVO> out = new ArrayList<>();
        for (RecommendItem item : recommendService.recommendCourses(sid, top)) {
            out.add(new CourseRecommendVO(item.getTargetId(), item.getTargetName(),
                    item.getScore(), item.getReason()));
        }
        return R.ok(out);
    }

    /** §4.6 图推荐 · 社团 */
    @GetMapping("/clubs")
    public R<List<ClubRecommendVO>> clubs(
            @RequestParam(required = false) String studentId,
            @RequestParam(required = false) Integer top,
            @RequestHeader(value = "X-User-Id", required = false) String headerUserId) {
        String sid = resolve(studentId, headerUserId);
        List<ClubRecommendVO> out = new ArrayList<>();
        for (RecommendItem item : recommendService.recommendClubs(sid, top)) {
            out.add(new ClubRecommendVO(item.getTargetId(), item.getTargetName(),
                    item.getScore(), item.getReason()));
        }
        return R.ok(out);
    }

    private String resolve(String studentId, String headerUserId) {
        if (studentId != null && !studentId.isBlank()) {
            return studentId;
        }
        if (headerUserId != null && !headerUserId.isBlank()) {
            return headerUserId;
        }
        throw new BizException(ErrorCode.PARAM_INVALID, "未指定 studentId，且网关未透传 X-User-Id");
    }
}
