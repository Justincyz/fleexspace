package com.fleexspace.platform.service;

import com.fleexspace.common.jpa.AdvisoryLock;
import org.springframework.beans.factory.annotation.Autowired;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.platform.domain.Announcement;
import com.fleexspace.platform.domain.BrandSetting;
import com.fleexspace.platform.domain.ExchangeRate;
import com.fleexspace.platform.repo.AnnouncementRepository;
import com.fleexspace.platform.repo.BrandSettingRepository;
import com.fleexspace.platform.repo.ExchangeRateRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 系统设置（TC-WP01-014）：汇率自维护（多币种 + 更新留痕）、品牌设置、公告发布。
 * 品牌/公告的最终呈现（OMS 登录页/页眉/首页）由前端读取本服务数据渲染。
 */
@Service
public class SystemSettingService {

    @Autowired AdvisoryLock advisoryLock;

    private final ExchangeRateRepository rateRepository;
    private final BrandSettingRepository brandRepository;
    private final AnnouncementRepository announcementRepository;
    private final AuditService auditService;

    public SystemSettingService(ExchangeRateRepository rateRepository,
                                BrandSettingRepository brandRepository,
                                AnnouncementRepository announcementRepository,
                                AuditService auditService) {
        this.rateRepository = rateRepository;
        this.brandRepository = brandRepository;
        this.announcementRepository = announcementRepository;
        this.auditService = auditService;
    }

    // ---------- 汇率 ----------

    /** 汇率自维护：同币对重复维护即更新，updatedAt 与审计双留痕（上次更新时间可查）。 */
    @Transactional
    public ExchangeRate upsertRate(Long tenantId, String fromCurrency, String toCurrency,
                                   BigDecimal rate, String operator) {
        if (fromCurrency != null && fromCurrency.equals(toCurrency)) {
            throw new BizException(ErrorCode.VALIDATION_FAILED, "源币种与目标币种不能相同");
        }
        advisoryLock.lock("exchange-rate:" + tenantId + ":" + fromCurrency + ":" + toCurrency); // 深挖五十五
        ExchangeRate er = rateRepository
                .findByTenantIdAndFromCurrencyAndToCurrency(tenantId, fromCurrency, toCurrency)
                .orElseGet(() -> {
                    ExchangeRate n = new ExchangeRate();
                    n.setTenantId(tenantId);
                    n.setFromCurrency(fromCurrency);
                    n.setToCurrency(toCurrency);
                    return n;
                });
        er.setRate(rate);
        ExchangeRate saved = rateRepository.save(er);
        auditService.record(tenantId, "EMPLOYEE", operator, "EXCHANGE_RATE_UPDATED",
                "ExchangeRate", String.valueOf(saved.getId()),
                fromCurrency + "->" + toCurrency + "=" + formatRate(rate));
        return saved;
    }

    /**
     * 审计明细汇率统一呈现（登记小项清理三，QA 第 38 轮登记③ / frontend §38 观察）：
     * 维护留痕此前为请求值原文、删除留痕为落库 scale-8 形（如 155.01000000），
     * 两处统一去尾零 plain 形（如 155.01），与前端 mock 数字形同形；仅呈现格式化，
     * 不改落库值与数值口径。
     */
    static String formatRate(BigDecimal rate) {
        return rate == null ? "null" : rate.stripTrailingZeros().toPlainString();
    }

    @Transactional(readOnly = true)
    public List<ExchangeRate> listRates(Long tenantId) {
        return rateRepository.findByTenantId(tenantId);
    }

    /** 汇率列表搜索（权限树「汇率列表搜索」）：关键字按币种代码不分大小写包含匹配源/目标币种，空关键字 = 全量。 */
    @Transactional(readOnly = true)
    public List<ExchangeRate> searchRates(Long tenantId, String keyword) {
        List<ExchangeRate> all = rateRepository.findByTenantId(tenantId);
        if (keyword == null || keyword.isBlank()) {
            return all;
        }
        String kw = keyword.trim().toUpperCase();
        return all.stream()
                .filter(r -> r.getFromCurrency().toUpperCase().contains(kw)
                        || r.getToCurrency().toUpperCase().contains(kw))
                .toList();
    }

    /** 汇率删除（权限树「汇率删除」）：租户内不存在回 404 不泄露他租户存在性，删除落审计 EXCHANGE_RATE_DELETED。 */
    @Transactional
    public void deleteRate(Long tenantId, Long rateId, String operator) {
        ExchangeRate er = rateRepository.findByTenantIdAndId(tenantId, rateId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "汇率不存在: " + rateId));
        String detail = er.getFromCurrency() + "->" + er.getToCurrency() + "=" + formatRate(er.getRate());
        rateRepository.delete(er);
        auditService.record(tenantId, "EMPLOYEE", operator, "EXCHANGE_RATE_DELETED",
                "ExchangeRate", String.valueOf(rateId), detail);
    }

    // ---------- 品牌 ----------

    /** 品牌设置（租户级一份）：Logo / 域名 / 主题色，保存即生效（前端读此渲染）。 */
    @Transactional
    public BrandSetting saveBrand(Long tenantId, String logoUrl, String domain,
                                  String themeColor, String operator) {
        advisoryLock.lock("brand-setting:" + tenantId); // 深挖五十五
        BrandSetting brand = brandRepository.findByTenantId(tenantId)
                .orElseGet(() -> {
                    BrandSetting n = new BrandSetting();
                    n.setTenantId(tenantId);
                    return n;
                });
        if (logoUrl != null) {
            brand.setLogoUrl(logoUrl);
        }
        if (domain != null) {
            brand.setDomain(domain);
        }
        if (themeColor != null) {
            brand.setThemeColor(themeColor);
        }
        BrandSetting saved = brandRepository.save(brand);
        auditService.record(tenantId, "EMPLOYEE", operator, "BRAND_SETTING_UPDATED",
                "BrandSetting", String.valueOf(saved.getId()), "themeColor=" + themeColor);
        return saved;
    }

    @Transactional(readOnly = true)
    public BrandSetting getBrand(Long tenantId) {
        return brandRepository.findByTenantId(tenantId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "品牌设置不存在"));
    }

    // ---------- 公告 ----------

    @Transactional
    public Announcement createAnnouncement(Long tenantId, String title, String contentHtml, String operator) {
        Announcement a = new Announcement();
        a.setTenantId(tenantId);
        a.setTitle(title);
        a.setContentHtml(contentHtml);
        a.setStatus(Announcement.Status.DRAFT);
        Announcement saved = announcementRepository.save(a);
        auditService.record(tenantId, "EMPLOYEE", operator, "ANNOUNCEMENT_CREATED",
                "Announcement", String.valueOf(saved.getId()), "title=" + title);
        return saved;
    }

    /** 发布：发布后 OMS 首页可见（listPublishedForOms）；草稿不在可见列表。 */
    @Transactional
    public Announcement publishAnnouncement(Long tenantId, Long announcementId, String operator) {
        Announcement a = announcementRepository.findByTenantIdAndId(tenantId, announcementId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "公告不存在: " + announcementId));
        if (a.getStatus() != Announcement.Status.DRAFT) {
            throw new BizException(ErrorCode.ILLEGAL_STATE_TRANSITION, "只有草稿公告可发布，当前: " + a.getStatus());
        }
        a.setStatus(Announcement.Status.PUBLISHED);
        a.setPublishedAt(Instant.now());
        Announcement saved = announcementRepository.save(a);
        auditService.record(tenantId, "EMPLOYEE", operator, "ANNOUNCEMENT_PUBLISHED",
                "Announcement", String.valueOf(saved.getId()), null);
        return saved;
    }

    /** OMS 首页可见公告：仅已发布，按发布时间倒序。 */
    @Transactional(readOnly = true)
    public List<Announcement> listPublishedForOms(Long tenantId) {
        return announcementRepository.findByTenantIdAndStatusOrderByPublishedAtDesc(
                tenantId, Announcement.Status.PUBLISHED);
    }
}
