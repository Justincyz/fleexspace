package com.fleexspace.outbound;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.inbound.service.ReturnService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.domain.Product;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TC-WP05-015（批次 L §L3）：服务商退件三端可见性——
 * OMS 可建类型只有买家/平台退件；服务商退件由系统自动判定（原路退回、跟踪号不变），
 * 三端无新建按钮属正确：服务端表现为人工建单被拒、系统归类可产生且可被查询标识。
 */
class ReturnVisibilityTest extends AbstractOutboundTest {

    @Autowired
    private ReturnService returnService;
    @Autowired
    private ReturnOrderRepository returnOrderRepository;

    @Test
    void tc015_providerReturnOnlyViaSystemClassification() {
        WarehouseFixture fx = newWarehouseFixture("W571");
        Customer customer = newCustomer();
        Product product = newProduct(customer, "SKU571-A", "BC571A", null, null, null, null);

        // OMS 类型目录：只有买家 / 平台
        assertEquals(List.of(ReturnOrder.Type.BUYER, ReturnOrder.Type.PLATFORM),
                returnService.omsCreatableTypes());

        // 人工建服务商退件被拒（无新建入口）
        BizException ex = assertThrows(BizException.class, () -> returnService.createReturn(TENANT,
                new ReturnService.CreateReturnCommand(ReturnOrder.Type.PROVIDER, customer.getId(),
                        fx.warehouse().getId(), "RTK571-P", null, false,
                        List.of(new ReturnService.LineSpec(product.getId(), 1))), OMS_OPERATOR));
        assertEquals(ErrorCode.MANUAL_CREATE_FORBIDDEN, ex.errorCode());

        // 系统自动归类产生（原路退回、跟踪号不变），且记录带 PROVIDER 标识可查（OMP 筛选/标识口径）
        ReturnOrder classified = returnService.classifyProviderReturn(TENANT, customer.getId(),
                fx.warehouse().getId(), "RTK571-AUTO",
                List.of(new ReturnService.LineSpec(product.getId(), 1)), "system");
        assertEquals(ReturnOrder.Type.PROVIDER, classified.getType());
        assertEquals("RTK571-AUTO", classified.getTrackingNo());
        assertTrue(returnOrderRepository.findByTenantIdAndId(TENANT, classified.getId()).isPresent());
    }
}
