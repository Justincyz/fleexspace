package com.fleexspace.app;

import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.masterdata.service.CustomerService;
import com.fleexspace.platform.domain.SourcePlatform;
import com.fleexspace.platform.domain.Store;
import com.fleexspace.platform.domain.Tenant;
import com.fleexspace.platform.service.StoreService;
import com.fleexspace.platform.service.TenantService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * TC-WP01-016：平台统一维度——平台与 ERP 同表同维度、以来源类型区分（规格 §4.5 裁决④）；
 * 平台特有信息走可扩展属性 ext_attrs（裁决③a），店铺密钥只存保险库引用、实体无明文字段（裁决③b）。
 * TC-WP02-010：店铺主数据——店铺代码创建后不可改。
 */
class StorePlatformTest extends AbstractIntegrationTest {

    @Autowired
    TenantService tenantService;
    @Autowired
    CustomerService customerService;
    @Autowired
    StoreService storeService;

    private static final AtomicInteger SEQ = new AtomicInteger();

    @Test
    void unifiedDimension_platformAndErpSeparatedBySourceType() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-SP-" + n, "平台租户" + n, "5PAE");
        Long tid = t.getId();
        storeService.createSource(tid, "amazon", "Amazon", SourcePlatform.SourceType.PLATFORM,
                "amazon-spapi", true, "op");
        storeService.createSource(tid, "metro", "Metro", SourcePlatform.SourceType.PLATFORM,
                null, false, "op");
        storeService.createSource(tid, "eccang", "易仓", SourcePlatform.SourceType.ERP,
                "eccang-api", false, "op");

        assertThat(storeService.listSources(tid, SourcePlatform.SourceType.PLATFORM))
                .extracting(SourcePlatform::getCode)
                .containsExactlyInAnyOrder("amazon", "metro");
        assertThat(storeService.listSources(tid, SourcePlatform.SourceType.ERP))
                .extracting(SourcePlatform::getCode)
                .containsExactly("eccang");
        // 授权型与非授权型同维度共存（authorizable 只是属性）
        assertThat(storeService.listSources(tid, SourcePlatform.SourceType.PLATFORM))
                .anySatisfy(p -> assertThat(p.isAuthorizable()).isTrue())
                .anySatisfy(p -> assertThat(p.isAuthorizable()).isFalse());
        // 来源代码唯一
        assertThatThrownBy(() -> storeService.createSource(tid, "amazon", "重复",
                SourcePlatform.SourceType.PLATFORM, null, true, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.DUPLICATE_CODE);
    }

    @Test
    void store_extAttrsRoundTrip_credentialRefOnly_shopCodeImmutable() {
        int n = SEQ.incrementAndGet();
        Tenant t = tenantService.createTenant("T-SP2-" + n, "店铺租户" + n, "5PAE");
        Long tid = t.getId();
        storeService.createSource(tid, "amazon", "Amazon", SourcePlatform.SourceType.PLATFORM,
                "amazon-spapi", true, "op");
        String admin = "sp-admin-" + n;
        Customer c = customerService.createCustomer(tid, new CustomerService.CreateCustomerCommand(
                "店铺客户", "公司", "US", admin, "Init#9kQ2x",
                admin + "@example.com", "13800011111", true, Set.of(),
                "cust@example.com", "13800011111"), "op");

        Store store = storeService.createStore(tid, new StoreService.CreateStoreCommand(
                c.getId(), "amazon", "SHOP-" + n, "测试店", "NA", "conn-1", "vault://store/" + n,
                Map.of("region", "NA", "seller_id", "A1B2C3", "marketplace", "US"), false), "op");

        Store fetched = storeService.getStore(tid, store.getId());
        // 平台特有信息经 ext_attrs JSON 往返无损（不落固定列）
        assertThat(fetched.getExtAttrs())
                .containsEntry("region", "NA")
                .containsEntry("seller_id", "A1B2C3")
                .containsEntry("marketplace", "US");
        // 密钥只有保险库引用
        assertThat(fetched.getCredentialRef()).isEqualTo("vault://store/" + n);

        // 店铺代码不可改
        assertThatThrownBy(() -> storeService.updateStore(tid, store.getId(), "OTHER-" + n, null,
                null, null, null, null, null, "op"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(ErrorCode.IMMUTABLE_FIELD);
        // 同代码改名放行
        Store renamed = storeService.updateStore(tid, store.getId(), "SHOP-" + n, "改名店",
                null, null, null, null, null, "op");
        assertThat(renamed.getName()).isEqualTo("改名店");
    }
}
