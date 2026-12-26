package com.fleexspace.masterdata.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.PdaBindToken;
import com.fleexspace.masterdata.domain.PdaDevice;
import com.fleexspace.masterdata.repo.PdaBindTokenRepository;
import com.fleexspace.masterdata.repo.PdaDeviceRepository;
import com.fleexspace.masterdata.repo.WarehouseRepository;
import com.fleexspace.platform.service.AuditService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;

/**
 * PDA 设备服务（设计 §5.2/§6）：绑定令牌签发/消费、设备注册、心跳、凭证校验。
 * 双因子：员工令牌（TokenAuthFilter）+ 设备凭证（本服务，X-Pda-Device-Id/Credential 头）；
 * 设备停用/凭证不符一律 403。凭证与绑定令牌只存 SHA-256 哈希。
 */
@Service
public class PdaDeviceService {

    public record RegisterResult(Long deviceId, Long warehouseId, String deviceCredential) {}
    public record HeartbeatResult(boolean forceUpgrade, String latestVersion) {}
    /** OMP 签发回执：绑定令牌明文仅此一次回显（生成二维码），库内只存哈希。 */
    public record BindTokenResult(String bindToken, Long warehouseId, Instant expiresAt) {}
    /** OMP 设备列表视图：永不回 credentialHash。 */
    public record DeviceView(Long id, Long warehouseId, String deviceSerial, String vendor,
                             String model, String appVersion, boolean enabled,
                             Instant lastHeartbeatAt, Integer batteryPercent,
                             Integer pendingSyncCount, Instant createdAt, Instant updatedAt) {
        static DeviceView of(PdaDevice d) {
            return new DeviceView(d.getId(), d.getWarehouseId(), d.getDeviceSerial(), d.getVendor(),
                    d.getModel(), d.getAppVersion(), d.isEnabled(), d.getLastHeartbeatAt(),
                    d.getBatteryPercent(), d.getPendingSyncCount(), d.getCreatedAt(), d.getUpdatedAt());
        }
    }
    public record DevicePage(java.util.List<DeviceView> items, long total, int page, int size) {}

    private static final Duration BIND_TOKEN_TTL = Duration.ofHours(24);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final PdaDeviceRepository deviceRepository;
    private final PdaBindTokenRepository bindTokenRepository;
    private final WarehouseRepository warehouseRepository;
    private final AuditService auditService;
    private final String latestVersion;
    private final String minVersion;

    public PdaDeviceService(PdaDeviceRepository deviceRepository,
                            PdaBindTokenRepository bindTokenRepository,
                            WarehouseRepository warehouseRepository,
                            AuditService auditService,
                            @Value("${fleex.pda.latest-version:1.0.0}") String latestVersion,
                            @Value("${fleex.pda.min-version:1.0.0}") String minVersion) {
        this.deviceRepository = deviceRepository;
        this.bindTokenRepository = bindTokenRepository;
        this.warehouseRepository = warehouseRepository;
        this.auditService = auditService;
        this.latestVersion = latestVersion;
        this.minVersion = minVersion;
    }

    /** 签发一次性绑定令牌（明文只回一次；OMP 端点走 issueBindTokenDetail 带过期时间）。 */
    @Transactional
    public String issueBindToken(Long tenantId, Long warehouseId, String operator) {
        return issueBindTokenDetail(tenantId, warehouseId, operator).bindToken();
    }

    /** OMP 设备管理面签发（backend/README §128）：审计留痕，令牌明文永不落审计。 */
    @Transactional
    public BindTokenResult issueBindTokenDetail(Long tenantId, Long warehouseId, String operator) {
        warehouseRepository.findByTenantIdAndId(tenantId, warehouseId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "仓库不存在: " + warehouseId));
        String plain = randomToken();
        PdaBindToken token = new PdaBindToken();
        token.setTenantId(tenantId);
        token.setWarehouseId(warehouseId);
        token.setTokenHash(sha256(plain));
        token.setExpiresAt(Instant.now().plus(BIND_TOKEN_TTL));
        token.setCreatedBy(operator);
        token.setUpdatedBy(operator);
        token = bindTokenRepository.save(token);
        auditService.record(tenantId, "EMPLOYEE", operator, "PDA_BIND_TOKEN_ISSUED",
                "PDA_BIND_TOKEN", String.valueOf(token.getId()),
                "warehouseId=" + warehouseId + " expiresAt=" + token.getExpiresAt());
        return new BindTokenResult(plain, warehouseId, token.getExpiresAt());
    }

    /** OMP 设备列表（仓库/启停筛选，size 1~200 钳制同其他查询面）。 */
    @Transactional(readOnly = true)
    public DevicePage listDevices(Long tenantId, Long warehouseId, Boolean enabled, int page, int size) {
        int p = Math.max(page, 0);
        int s = Math.min(Math.max(size, 1), 200);
        var pageable = PageRequest.of(p, s, Sort.by(Sort.Direction.DESC, "id"));
        Page<PdaDevice> result;
        if (warehouseId != null && enabled != null) {
            result = deviceRepository.findByTenantIdAndWarehouseIdAndEnabled(tenantId, warehouseId, enabled, pageable);
        } else if (warehouseId != null) {
            result = deviceRepository.findByTenantIdAndWarehouseId(tenantId, warehouseId, pageable);
        } else if (enabled != null) {
            result = deviceRepository.findByTenantIdAndEnabled(tenantId, enabled, pageable);
        } else {
            result = deviceRepository.findByTenantId(tenantId, pageable);
        }
        return new DevicePage(result.getContent().stream().map(DeviceView::of).toList(),
                result.getTotalElements(), p, s);
    }

    /**
     * OMP 停用/启用设备：停用即全扫码端点 403（authenticate 口径）；他租户 id 一律 404。
     * 登记（深挖二十九轮，维持现状待总控定案）：停用不轮换凭证——重新启用后旧凭证
     * 仍有效；同序列号凭新绑定令牌重注册即轮换凭证并复活已停用设备（register
     * 不拒重注册，审计记 wasEnabled）。是否改「停用即轮换/重注册须审批」待总控拍板。
     */
    @Transactional
    public DeviceView setEnabled(Long tenantId, Long deviceId, boolean enabled, String operator) {
        PdaDevice device = deviceRepository.findByTenantIdAndId(tenantId, deviceId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "设备不存在: " + deviceId));
        device.setEnabled(enabled);
        device.setUpdatedBy(operator);
        device = deviceRepository.save(device);
        auditService.record(tenantId, "EMPLOYEE", operator,
                enabled ? "PDA_DEVICE_ENABLED" : "PDA_DEVICE_DISABLED",
                "PDA_DEVICE", String.valueOf(device.getId()),
                "warehouseId=" + device.getWarehouseId() + " deviceSerial=" + device.getDeviceSerial());
        return DeviceView.of(device);
    }

    @Transactional
    public RegisterResult register(Long tenantId, String bindToken, String deviceSerial,
                                   String vendor, String model, String appVersion, String operator) {
        // 深挖二十九轮：锁令牌行后再查消费态，并发同令牌注册恰一成功（防双花）
        PdaBindToken token = bindTokenRepository.findByTenantIdAndTokenHashLocked(tenantId, sha256(bindToken))
                .orElseThrow(() -> new BizException(ErrorCode.VALIDATION_FAILED, "绑定令牌无效"));
        if (token.getConsumedAt() != null || token.getExpiresAt().isBefore(Instant.now())) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "绑定令牌已使用或已过期");
        }
        var existing = deviceRepository.findByTenantIdAndDeviceSerial(tenantId, deviceSerial);
        if (existing.isPresent() && !existing.get().getWarehouseId().equals(token.getWarehouseId())) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "设备已注册到其他仓库");
        }
        // 深挖二十轮：注册/凭证轮换此前零审计——同序列号重注册即轮换凭证并复活
        // 已停用设备，无痕不可追责。先记既有状态，落审计时区分首注册与轮换。
        boolean rotating = existing.isPresent();
        boolean wasEnabled = existing.map(PdaDevice::isEnabled).orElse(false);
        String credential = randomToken();
        PdaDevice device = existing.orElseGet(PdaDevice::new);
        device.setTenantId(tenantId);
        device.setWarehouseId(token.getWarehouseId());
        device.setDeviceSerial(deviceSerial);
        device.setVendor(vendor);
        device.setModel(model);
        device.setAppVersion(appVersion);
        device.setCredentialHash(sha256(credential));
        device.setEnabled(true);
        if (!rotating) {
            device.setCreatedBy(operator);
        }
        device.setUpdatedBy(operator);
        device = deviceRepository.save(device);
        token.setConsumedAt(Instant.now());
        token.setConsumedDeviceId(device.getId());
        token.setUpdatedBy(operator);
        bindTokenRepository.save(token);
        // 审计 detail 只记仓库/绑定令牌 id 与复活标记，永不记凭证/令牌原文或哈希
        auditService.record(tenantId, "EMPLOYEE", operator,
                rotating ? "PDA_CREDENTIAL_ROTATED" : "PDA_DEVICE_REGISTERED",
                "PDA_DEVICE", String.valueOf(device.getId()),
                "warehouseId=" + device.getWarehouseId() + " bindTokenId=" + token.getId()
                        + (rotating ? " wasEnabled=" + wasEnabled : ""));
        return new RegisterResult(device.getId(), device.getWarehouseId(), credential);
    }

    @Transactional
    public HeartbeatResult heartbeat(Long tenantId, Long deviceId, String credential,
                                     String appVersion, Integer batteryPercent, Integer pendingSyncCount) {
        if (deviceId == null || credential == null || credential.isBlank()) {
            throw new BizException(ErrorCode.FORBIDDEN, "缺少设备凭证");
        }
        // 深挖二十九轮：原子条件更新替代 load-modify-save——enabled=true 且
        // credential_hash 匹配才落心跳字段，0 行（停用/凭证不符/不存在）403，
        // 并发停用/凭证轮换不被心跳旧快照覆盖。
        int updated = deviceRepository.updateHeartbeatIfEnabled(tenantId, deviceId,
                sha256(credential), appVersion, batteryPercent, pendingSyncCount, Instant.now());
        if (updated == 0) {
            throw new BizException(ErrorCode.FORBIDDEN, "设备凭证无效或设备已停用");
        }
        return new HeartbeatResult(compareVersion(appVersion, minVersion) < 0, latestVersion);
    }

    /** 设备凭证校验：缺失/不符/停用一律 403（设计 §5.2 双因子）。 */
    public PdaDevice authenticate(Long tenantId, Long deviceId, String credential) {
        if (deviceId == null || credential == null || credential.isBlank()) {
            throw new BizException(ErrorCode.FORBIDDEN, "缺少设备凭证");
        }
        PdaDevice device = deviceRepository.findByTenantIdAndId(tenantId, deviceId)
                .orElseThrow(() -> new BizException(ErrorCode.FORBIDDEN, "设备凭证无效"));
        if (!device.isEnabled()) {
            throw new BizException(ErrorCode.FORBIDDEN, "设备已停用");
        }
        if (!MessageDigest.isEqual(device.getCredentialHash().getBytes(StandardCharsets.UTF_8),
                sha256(credential).getBytes(StandardCharsets.UTF_8))) {
            throw new BizException(ErrorCode.FORBIDDEN, "设备凭证无效");
        }
        return device;
    }

    static String sha256(String plain) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(plain.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static int compareVersion(String a, String b) {
        String[] pa = a == null ? new String[0] : a.split("\\.");
        String[] pb = b == null ? new String[0] : b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int va = i < pa.length ? parseInt(pa[i]) : 0;
            int vb = i < pb.length ? parseInt(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s.replaceAll("\\D.*$", "")); }
        catch (NumberFormatException e) { return 0; }
    }
}
