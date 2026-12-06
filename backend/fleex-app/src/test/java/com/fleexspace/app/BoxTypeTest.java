package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.BoxTypeService;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TC-WP02-008（部分）：箱型主数据——客户内条码唯一；删除守卫 SPI 已就位
 * （入库单引用箱型的关联校验随 WP-04 入库单落地后接入同一 SPI，另行标注）。
 */
class BoxTypeTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    BoxTypeService boxTypeService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Test
    void boxType_barcodeUniquePerCustomer_andCrudWorks() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-BX-" + n, "箱型租户" + n, "5PAE");
        Long tid = t.getId();
        String admin = "bx-admin-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "箱型客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800016666", true, Set.of(),
                "cust@example.com", "13800016666"), "op");

        var box = boxTypeService.createBoxType(tid, c.getId(), "BOX-" + n, "标准箱",
                new BigDecimal("40"), new BigDecimal("30"), new BigDecimal("20"),
                new BigDecimal("1.2"), "op");
        assertThat(box.getId()).isNotNull();
        assertThat(boxTypeService.listByCustomer(tid, c.getId())).hasSize(1);

        assertThatThrownBy(() -> boxTypeService.createBoxType(tid, c.getId(), "BOX-" + n, "重复箱",
                new BigDecimal("10"), new BigDecimal("10"), new BigDecimal("10"),
                new BigDecimal("0.5"), "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);

        // 当前无引用实现（WP-04 未落地）→ 删除放行；SPI 接入后被引用箱型将在此被拦截
        boxTypeService.deleteBoxType(tid, box.getId(), "op");
        assertThat(boxTypeService.listByCustomer(tid, c.getId())).isEmpty();
    }
}
