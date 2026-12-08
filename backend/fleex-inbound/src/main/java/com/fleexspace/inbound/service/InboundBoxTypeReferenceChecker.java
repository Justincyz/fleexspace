package com.fleexspace.inbound.service;

import com.fleexspace.inbound.repo.BoxInventoryRepository;
import com.fleexspace.inbound.repo.InboundBoxRepository;
import com.fleexspace.masterdata.domain.BoxType;
import com.fleexspace.masterdata.repo.BoxTypeRepository;
import com.fleexspace.masterdata.service.BoxTypeReferenceChecker;
import org.springframework.stereotype.Component;

/**
 * 箱型引用判定（TC-WP02-008）：箱型与入库侧的关联是箱条码（客户内唯一），无 ID 外键。
 * 同客户名下满足任一即视为被引用——① 入库单下有以该条码收货的入库箱（InboundBox，
 * 客户归属经入库单判定）；② 有以该条码记账的箱库存行（BoxInventory，含已耗尽行：
 * 与产品引用判定同口径，删除不得抹掉库存/收货历史）。上架行（PutawayLine）的箱条码
 * 是入库箱的衍生留痕，已被 ① 覆盖，不另查。
 */
@Component
public class InboundBoxTypeReferenceChecker implements BoxTypeReferenceChecker {

    private final BoxTypeRepository boxTypeRepository;
    private final InboundBoxRepository inboundBoxRepository;
    private final BoxInventoryRepository boxInventoryRepository;

    public InboundBoxTypeReferenceChecker(BoxTypeRepository boxTypeRepository,
                                          InboundBoxRepository inboundBoxRepository,
                                          BoxInventoryRepository boxInventoryRepository) {
        this.boxTypeRepository = boxTypeRepository;
        this.inboundBoxRepository = inboundBoxRepository;
        this.boxInventoryRepository = boxInventoryRepository;
    }

    @Override
    public boolean isReferenced(Long tenantId, Long boxTypeId) {
        BoxType box = boxTypeRepository.findByTenantIdAndId(tenantId, boxTypeId).orElse(null);
        if (box == null) {
            return false;
        }
        return inboundBoxRepository.existsByTenantIdAndCustomerIdAndBoxBarcode(
                tenantId, box.getCustomerId(), box.getBarcode())
                || boxInventoryRepository.existsByTenantIdAndCustomerIdAndBoxBarcode(
                tenantId, box.getCustomerId(), box.getBarcode());
    }
}
