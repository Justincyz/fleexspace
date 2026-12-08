package com.fleexspace.masterdata.service;

import com.fleexspace.platform.domain.VerificationChallenge;
import com.fleexspace.platform.repo.VerificationChallengeRepository;
import org.springframework.stereotype.Service;

/**
 * OMS 多阶段登录的 REST 适配层（安全轮·鉴权缺口补齐，frontend/README §16.9 缺口②）：
 * 把服务层既有登录链 {@link OmsSessionService}（beginLogin / completeForcedChange /
 * verifyChallenge，WP-01 既有口径）按阶段暴露给 REST——本类不改链本体、不新增状态，
 * 只做结果整形：阶段名沿服务层 LoginStage；SUCCESS 带正式令牌（链末端签发的同族
 * REST 令牌）；VERIFICATION_REQUIRED 带挑战 id + 通道 + 掩码后的投递目标
 * （供页面提示「验证码已发送至 138****3333」，不回明文目标、更不回验证码）。
 * 各阶段的错误码与拦截顺序全部沿服务层既有定义（AUTH_FAILED / ACCOUNT_DISABLED /
 * MUST_CHANGE_PASSWORD 阶段推进 / PASSWORD_POLICY_VIOLATION / VERIFICATION_FAILED）。
 * 本类不另开事务：改密/发挑战/签发会话等写操作由链本体方法的事务边界自管。
 */
@Service
public class OmsStagedLoginService {

    /**
     * 阶段响应：stage 三值沿 OmsSessionService.LoginStage；
     * token 仅 SUCCESS 非空；challengeId/channel/targetMasked 仅 VERIFICATION_REQUIRED 非空。
     */
    public record StageView(String stage, String account, String token,
                            Long challengeId, String channel, String targetMasked) {
    }

    private final OmsSessionService sessionService;
    private final VerificationChallengeRepository challengeRepository;

    public OmsStagedLoginService(OmsSessionService sessionService,
                                 VerificationChallengeRepository challengeRepository) {
        this.sessionService = sessionService;
        this.challengeRepository = challengeRepository;
    }

    /** 登录第一步：密码校验后按账号状态推进（须改密 / 受信任设备直达 / 新设备发挑战）。 */
    public StageView begin(Long tenantId, String account, String rawPassword, String deviceId) {
        return toView(tenantId, sessionService.beginLogin(tenantId, account, rawPassword, deviceId));
    }

    /** 强制改密：凭账号 + 旧密码完成改密（服务层改密入口自带旧密码校验与密码策略），随后按设备信任状态推进。 */
    public StageView changePassword(Long tenantId, String account, String oldRawPassword,
                                    String newRawPassword, String deviceId) {
        return toView(tenantId, sessionService.completeForcedChange(
                tenantId, account, oldRawPassword, newRawPassword, deviceId));
    }

    /** 二次验证提交：码对 → 信任设备并签发正式令牌；码错/过期/已用 → VERIFICATION_FAILED（服务层口径）。 */
    public StageView verify(Long tenantId, Long challengeId, String plainCode) {
        return toView(tenantId, sessionService.verifyChallenge(tenantId, challengeId, plainCode));
    }

    private StageView toView(Long tenantId, OmsSessionService.LoginOutcome outcome) {
        String channel = null;
        String targetMasked = null;
        if (outcome.stage() == OmsSessionService.LoginStage.VERIFICATION_REQUIRED
                && outcome.challengeId() != null) {
            VerificationChallenge challenge = challengeRepository
                    .findByTenantIdAndId(tenantId, outcome.challengeId())
                    .orElse(null);
            if (challenge != null) {
                channel = challenge.getChannel().name();
                targetMasked = maskTarget(challenge.getChannel(), challenge.getTarget());
            }
        }
        return new StageView(outcome.stage().name(), outcome.account(), outcome.bearerToken(),
                outcome.challengeId(), channel, targetMasked);
    }

    /** 投递目标掩码：手机号留首 3 尾 4，邮箱留首字符与域名；目标缺失/过短一律全掩。 */
    static String maskTarget(VerificationChallenge.Channel channel, String target) {
        if (target == null || target.isBlank()) {
            return null;
        }
        if (channel == VerificationChallenge.Channel.EMAIL) {
            int at = target.indexOf('@');
            if (at > 1) {
                return target.charAt(0) + "***" + target.substring(at);
            }
            return "***";
        }
        if (target.length() >= 8) {
            return target.substring(0, 3) + "****" + target.substring(target.length() - 4);
        }
        return "****";
    }
}
