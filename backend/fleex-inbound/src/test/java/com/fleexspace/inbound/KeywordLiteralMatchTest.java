package com.fleexspace.inbound;

import com.fleexspace.inbound.domain.ClaimOrder;
import com.fleexspace.inbound.domain.InboundOrder;
import com.fleexspace.inbound.domain.ReturnOrder;
import com.fleexspace.inbound.repo.ClaimOrderRepository;
import com.fleexspace.inbound.repo.InboundOrderRepository;
import com.fleexspace.inbound.repo.ReturnOrderRepository;
import com.fleexspace.inbound.service.ClaimQueryService;
import com.fleexspace.inbound.service.InboundQueryService;
import com.fleexspace.inbound.service.ReturnQueryService;
import com.fleexspace.masterdata.domain.Customer;
import com.fleexspace.platform.domain.OmsAccount;
import com.fleexspace.platform.repo.OmsAccountRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * D-84-01（QA 第 84 轮 R84-02/03）：认领/入库/退件三查询面 keyword 含
 * %/_/\ 时须按字面命中。服务层 escapeLike 已转义，但三仓储 JPQL
 * {@code like :keywordPattern} 无 ESCAPE 子句时转义反斜杠被当字面要求，
 * 字面搜索返回空。本例三面各造 %/_/\ 字面件 + 同位 X 对照件钉住：
 * 含通配符的 keyword 只命中字面件、不命中对照件（通配符不泄漏）。
 */
class KeywordLiteralMatchTest extends AbstractInboundTest {

    private static final AtomicInteger SEQ = new AtomicInteger(0);

    @Autowired
    private ClaimOrderRepository claimRepository;
    @Autowired
    private InboundOrderRepository inboundRepository;
    @Autowired
    private ReturnOrderRepository returnRepository;
    @Autowired
    private OmsAccountRepository omsAccountRepository;
    @Autowired
    private ClaimQueryService claimQueryService;
    @Autowired
    private InboundQueryService inboundQueryService;
    @Autowired
    private ReturnQueryService returnQueryService;

    /** 每面三组字面件跟踪号（%/_\）与同位 X 对照件，keyword 逐组断言只命中字面件。 */
    private record Fixture(String pct, String pctControl, String under, String underControl,
                           String backslash, String backslashControl) {
    }

    private Fixture fixture(String tag) {
        String p = "D84" + tag + SEQ.incrementAndGet() + "Z";
        return new Fixture(p + "%A", p + "XA", p + "_B", p + "XB", p + "\\C", p + "XC");
    }

    private List<String> trackings(Fixture f) {
        return List.of(f.pct(), f.pctControl(), f.under(), f.underControl(),
                f.backslash(), f.backslashControl());
    }

    @Test
    void claimKeywordMatchesPercentUnderscoreBackslashLiterally() {
        WarehouseFixture wh = newWarehouseFixture("D84CL" + SEQ.incrementAndGet());
        Fixture f = fixture("CL");
        for (String tracking : trackings(f)) {
            ClaimOrder c = new ClaimOrder();
            c.setTenantId(TENANT);
            c.setDocNo("D84CL" + SEQ.incrementAndGet());
            c.setWarehouseId(wh.warehouse().getId());
            c.setTrackingNo(tracking);
            c.setOperationType(ClaimOrder.OperationType.DIRECT_CREATE);
            c.setExpiryDate(LocalDate.now().plusDays(30));
            claimRepository.save(c);
        }
        assertEquals(List.of(f.pct()), claimQueryService
                .pageForTenant(TENANT, null, null, null, f.pct(), 0, 50)
                .items().stream().map(ClaimOrder::getTrackingNo).toList());
        assertEquals(List.of(f.under()), claimQueryService
                .pageForTenant(TENANT, null, null, null, f.under(), 0, 50)
                .items().stream().map(ClaimOrder::getTrackingNo).toList());
        assertEquals(List.of(f.backslash()), claimQueryService
                .pageForTenant(TENANT, null, null, null, f.backslash(), 0, 50)
                .items().stream().map(ClaimOrder::getTrackingNo).toList());
    }

    @Test
    void inboundKeywordMatchesPercentUnderscoreBackslashLiterally() {
        WarehouseFixture wh = newWarehouseFixture("D84IN" + SEQ.incrementAndGet());
        Customer customer = newCustomer();
        String account = newOmsAccount(customer);
        Fixture f = fixture("IN");
        for (String tracking : trackings(f)) {
            InboundOrder o = new InboundOrder();
            o.setTenantId(TENANT);
            o.setDocNo("D84IN" + SEQ.incrementAndGet());
            o.setCustomerId(customer.getId());
            o.setWarehouseId(wh.warehouse().getId());
            o.setArrivalType(InboundOrder.ArrivalType.EXPRESS_PARCEL);
            o.setTrackingNo(tracking);
            inboundRepository.save(o);
        }
        assertEquals(List.of(f.pct()), inboundQueryService
                .pageForCustomer(TENANT, account, null, null, f.pct(), null, null, 0, 50)
                .items().stream().map(InboundOrder::getTrackingNo).toList());
        assertEquals(List.of(f.under()), inboundQueryService
                .pageForCustomer(TENANT, account, null, null, f.under(), null, null, 0, 50)
                .items().stream().map(InboundOrder::getTrackingNo).toList());
        assertEquals(List.of(f.backslash()), inboundQueryService
                .pageForCustomer(TENANT, account, null, null, f.backslash(), null, null, 0, 50)
                .items().stream().map(InboundOrder::getTrackingNo).toList());
    }

    @Test
    void returnKeywordMatchesPercentUnderscoreBackslashLiterally() {
        WarehouseFixture wh = newWarehouseFixture("D84RT" + SEQ.incrementAndGet());
        Customer customer = newCustomer();
        String account = newOmsAccount(customer);
        Fixture f = fixture("RT");
        for (String tracking : trackings(f)) {
            ReturnOrder o = new ReturnOrder();
            o.setTenantId(TENANT);
            o.setDocNo("D84RT" + SEQ.incrementAndGet());
            o.setType(ReturnOrder.Type.BUYER);
            o.setCustomerId(customer.getId());
            o.setWarehouseId(wh.warehouse().getId());
            o.setTrackingNo(tracking);
            returnRepository.save(o);
        }
        assertEquals(List.of(f.pct()), returnQueryService
                .pageForCustomer(TENANT, account, null, null, null, f.pct(), null, null, 0, 50)
                .items().stream().map(ReturnOrder::getTrackingNo).toList());
        assertEquals(List.of(f.under()), returnQueryService
                .pageForCustomer(TENANT, account, null, null, null, f.under(), null, null, 0, 50)
                .items().stream().map(ReturnOrder::getTrackingNo).toList());
        assertEquals(List.of(f.backslash()), returnQueryService
                .pageForCustomer(TENANT, account, null, null, null, f.backslash(), null, null, 0, 50)
                .items().stream().map(ReturnOrder::getTrackingNo).toList());
    }

    private String newOmsAccount(Customer customer) {
        String account = "d84cust" + SEQ.incrementAndGet();
        OmsAccount acc = new OmsAccount();
        acc.setTenantId(TENANT);
        acc.setCustomerId(customer.getId());
        acc.setAccount(account);
        acc.setPasswordHash("x");
        acc.setType(OmsAccount.Type.ADMIN);
        omsAccountRepository.save(acc);
        return account;
    }
}
