package com.fleexspace.platform.service;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.SourcePlatform;
import com.fleexspace.platform.domain.Store;
import com.fleexspace.platform.repo.SourcePlatformRepository;
import com.fleexspace.platform.repo.StoreRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

/**
 * 平台与店铺主数据（规格 §4.5 / TC-WP01-016 / TC-WP02-010）。
 * 平台与 ERP 共用 SourcePlatform 一个维度（source_type 标记区分）；
 * 店铺代码★不可改；平台特有字段进 ext_attrs；密钥只留保险库引用。
 */
@Service
public class StoreService {

    private final SourcePlatformRepository platformRepository;
    private final StoreRepository storeRepository;
    private final AuditService auditService;

    public StoreService(SourcePlatformRepository platformRepository,
                        StoreRepository storeRepository,
                        AuditService auditService) {
        this.platformRepository = platformRepository;
        this.storeRepository = storeRepository;
        this.auditService = auditService;
    }

    // ---------- 来源维度 ----------

    @Transactional
    public SourcePlatform createSource(Long tenantId, String code, String name,
                                       SourcePlatform.SourceType sourceType, String adapterId,
                                       boolean authorizable, String operator) {
        if (platformRepository.existsByTenantIdAndCode(tenantId, code)) {
            throw new BizException(ErrorCode.DUPLICATE_CODE, "来源代码已存在: " + code);
        }
        SourcePlatform p = new SourcePlatform();
        p.setTenantId(tenantId);
        p.setCode(code);
        p.setName(name);
        p.setSourceType(sourceType);
        p.setAdapterId(adapterId);
        p.setAuthorizable(authorizable);
        SourcePlatform saved = platformRepository.save(p);
        auditService.record(tenantId, "EMPLOYEE", operator, "SOURCE_PLATFORM_CREATED",
                "SourcePlatform", String.valueOf(saved.getId()), "code=" + code + ",type=" + sourceType);
        return saved;
    }

    @Transactional(readOnly = true)
    public List<SourcePlatform> listSources(Long tenantId, SourcePlatform.SourceType sourceType) {
        return platformRepository.findByTenantIdAndSourceType(tenantId, sourceType);
    }

    // ---------- 店铺 ----------

    public record CreateStoreCommand(Long customerId, String sourceCode, String shopCode, String name,
                                     String siteRegion, String connectionId, String credentialRef,
                                     Map<String, String> extAttrs, boolean inventorySyncEnabled) {
    }

    @Transactional
    public Store createStore(Long tenantId, CreateStoreCommand cmd, String operator) {
        platformRepository.findByTenantIdAndCode(tenantId, cmd.sourceCode())
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "来源不存在: " + cmd.sourceCode()));
        Store s = new Store();
        s.setTenantId(tenantId);
        s.setCustomerId(cmd.customerId());
        s.setSourceCode(cmd.sourceCode());
        s.setShopCode(cmd.shopCode());
        s.setName(cmd.name());
        s.setSiteRegion(cmd.siteRegion());
        s.setConnectionId(cmd.connectionId());
        s.setCredentialRef(cmd.credentialRef());
        if (cmd.extAttrs() != null) {
            s.setExtAttrs(cmd.extAttrs());
        }
        s.setInventorySyncEnabled(cmd.inventorySyncEnabled());
        Store saved = storeRepository.save(s);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "STORE_CREATED",
                "Store", String.valueOf(saved.getId()),
                "source=" + cmd.sourceCode() + ",shop=" + cmd.shopCode());
        return saved;
    }

    /**
     * 更新店铺：name/siteRegion/extAttrs/状态可改；
     * 请求携带与现值不同的 shopCode → 直接拒绝（★ 创建后不可改，规格 §4.5）。
     * 凭证只允许换引用（credentialRef），本服务没有任何接收密钥明文的入口。
     */
    @Transactional
    public Store updateStore(Long tenantId, Long storeId, String shopCode, String name,
                             String siteRegion, Map<String, String> extAttrs,
                             Store.AuthStatus authStatus, Store.SyncStatus syncStatus,
                             String credentialRef, String operator) {
        Store s = storeRepository.findByTenantIdAndId(tenantId, storeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "店铺不存在: " + storeId));
        if (shopCode != null && !shopCode.equals(s.getShopCode())) {
            throw new BizException(ErrorCode.IMMUTABLE_FIELD, "店铺代码创建后不可改: " + s.getShopCode());
        }
        if (name != null) {
            s.setName(name);
        }
        if (siteRegion != null) {
            s.setSiteRegion(siteRegion);
        }
        if (extAttrs != null) {
            s.setExtAttrs(extAttrs);
        }
        if (authStatus != null) {
            s.setAuthStatus(authStatus);
        }
        if (syncStatus != null) {
            s.setSyncStatus(syncStatus);
        }
        if (credentialRef != null) {
            s.setCredentialRef(credentialRef);
        }
        Store saved = storeRepository.save(s);
        auditService.record(tenantId, "OMS_ACCOUNT", operator, "STORE_UPDATED",
                "Store", String.valueOf(saved.getId()), null);
        return saved;
    }

    @Transactional(readOnly = true)
    public Store getStore(Long tenantId, Long storeId) {
        return storeRepository.findByTenantIdAndId(tenantId, storeId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "店铺不存在: " + storeId));
    }

    @Transactional(readOnly = true)
    public List<Store> listStores(Long tenantId, Long customerId) {
        return storeRepository.findByTenantIdAndCustomerId(tenantId, customerId);
    }
}
