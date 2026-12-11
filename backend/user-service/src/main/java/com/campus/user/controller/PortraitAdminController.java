package com.campus.user.controller;

import com.campus.common.api.ErrorCode;
import com.campus.common.api.R;
import com.campus.common.exception.BizException;
import com.campus.user.dto.PortraitWeightsVO;
import com.campus.user.service.PortraitWeightService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 画像权重管理（API 契约 §2.9，Q-D2）。权重的权威源是 Nacos，PUT 只做合法性校验与配置镜像提示。
 */
@RestController
@RequestMapping("/api/admin/portrait")
public class PortraitAdminController {

    private final PortraitWeightService weightService;

    public PortraitAdminController(PortraitWeightService weightService) {
        this.weightService = weightService;
    }

    @GetMapping("/weights")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('user:portrait:config')")
    public R<PortraitWeightsVO> weights() {
        return R.ok(weightService.current());
    }

    @PutMapping("/weights")
    @PreAuthorize("hasRole('ADMIN') and hasAuthority('user:portrait:config')")
    public R<PortraitWeightsVO> updateWeights(@RequestBody PortraitWeightsVO request) {
        if (!PortraitWeightService.isValidPotentialSum(request.getPotential())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "potential 五项权重之和必须等于 1.00");
        }
        if (request.getActivity() != null && !request.getActivity().isEmpty()
                && !PortraitWeightService.isValidActivitySum(request.getActivity())) {
            throw new BizException(ErrorCode.PARAM_INVALID, "activity 四项权重之和必须等于 1.00");
        }
        // 权威源为 Nacos：此处返回校验结果 + 当前生效值，发布动作由运维提交 Nacos 配置
        return R.ok(weightService.current());
    }
}
