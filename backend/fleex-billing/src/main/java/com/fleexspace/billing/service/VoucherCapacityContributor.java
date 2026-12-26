package com.fleexspace.billing.service;

import com.fleexspace.billing.repo.RechargeVoucherAttachmentRepository;
import com.fleexspace.platform.service.AttachmentCapacityContributor;
import org.springframework.stereotype.Component;

/**
 * 充值凭证容量贡献者（深挖二十五轮）：凭证与公告附件共用同一存储卷，
 * READY+QUARANTINED size_bytes 并入租户容量水位（销 §147 登记）。
 * 深挖三十二轮保留期清理标 REMOVED 后不再计量（水位随清理释放）。
 */
@Component
public class VoucherCapacityContributor implements AttachmentCapacityContributor {

    private final RechargeVoucherAttachmentRepository voucherRepository;

    public VoucherCapacityContributor(RechargeVoucherAttachmentRepository voucherRepository) {
        this.voucherRepository = voucherRepository;
    }

    @Override
    public String name() {
        return "voucher";
    }

    @Override
    public long usedBytes(Long tenantId) {
        return voucherRepository.sumStoredBytesByTenantId(tenantId);
    }
}
