package com.fleexspace.inbound.service;

import com.fleexspace.inbound.domain.InboundOrder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
* 入库操作费占位计算：默认 $0.5/件——取自 MUSETEST 总报价方案 QS26112100 的入库操作费
* 实测口径（Phase 1 实扣锚点：入库费用单 5 件 = $5.0000、HEAVY 1 件入库费 $0.5000）。
* 这只是 WP-04 为验证「生成时点 + 单据结构」用的占位费率，不是计费引擎：
* WP-07 将按报价方案（计费变量/条件变量/分档）实现真实计算并替换本类，届时黄金锚点逐条比对。
*/
@Component
public class PlaceholderInboundFeeCalculator implements InboundFeeCalculator {

public static final String FEE_ITEM_NAME = "入库操作费";
public static final BigDecimal DEFAULT_RATE = new BigDecimal("0.5");

private final Map<Long, BigDecimal> rateByTenant = new ConcurrentHashMap<>();

/** 占位费率可按租户覆盖（测试/联调用）；生产口径由 WP-07 方案驱动，不走此入口。 */
public void setRate(Long tenantId, BigDecimal rate) {
rateByTenant.put(tenantId, rate);
}

public BigDecimal rateFor(Long tenantId) {
return rateByTenant.getOrDefault(tenantId, DEFAULT_RATE);
}

@Override
public List<FeeLineDraft> calculate(InboundOrder order, List<QtyBasis> basis) {
BigDecimal rate = rateFor(order.getTenantId());
return basis.stream()
.filter(b -> b.qty() > 0)
.map(b -> new FeeLineDraft(FEE_ITEM_NAME, b.qty(), rate,
rate.multiply(BigDecimal.valueOf(b.qty())).setScale(4, RoundingMode.HALF_UP)))
.toList();
}
}
