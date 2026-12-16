package com.fleexspace.integration.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fleexspace.common.api.ApiResponse;
import com.fleexspace.common.error.BizException;
import com.fleexspace.common.error.ErrorCode;
import com.fleexspace.integration.domain.IntegrationConnection;
import com.fleexspace.integration.domain.ForecastPoolEntry;
import com.fleexspace.integration.service.ForecastPoolService;
import com.fleexspace.integration.service.IntegrationConnectionService;
import com.fleexspace.integration.service.OrderPoolService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 对外推单 API 面（契约 contracts/integration.openapi.yaml v1.2.0）：
 * 路径 /openapi/v1/** 与三端业务面隔离（架构设计 §2.9 独立部署面），
 * 鉴权 = AppKey + HMAC-SHA256 签名（X-App-Key / X-Timestamp / X-Signature，
 * 签名串 timestamp + "." + body，GET 时 body 为空串）。
 * 推单先进订单池（定案①），回执结构化逐单明示；业务身份键必填（定案⑤）。
 */
@RestController
@RequestMapping("/openapi/v1")
public class OpenApiIntegrationController {

    private final IntegrationConnectionService connectionService;
    private final OrderPoolService poolService;
    private final ForecastPoolService forecastPoolService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OpenApiIntegrationController(IntegrationConnectionService connectionService,
                                        OrderPoolService poolService,
                                        ForecastPoolService forecastPoolService) {
        this.connectionService = connectionService;
        this.poolService = poolService;
        this.forecastPoolService = forecastPoolService;
    }

    private IntegrationConnection auth(String appKey, String timestamp, String signature,
                                       String body) {
        return connectionService.authenticate(appKey, timestamp, signature, body);
    }

    /** 推单摄入：重复推单返回原单（duplicate=true），不重复建单。 */
    @PostMapping("/orders")
    public ApiResponse<OrderPoolService.PushReceipt> pushOrder(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody String rawBody) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, rawBody);
        OrderPoolService.PushOrderCommand cmd;
        try {
            cmd = objectMapper.readValue(rawBody, OrderPoolService.PushOrderCommand.class);
        } catch (Exception e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "推单报文不是合法 JSON 或字段类型不符: " + e.getMessage());
        }
        return ApiResponse.ok(poolService.push(conn, cmd, rawBody));
    }

    /** 取消请求：已提交仓库拒绝并明示走截单。 */
    @PostMapping("/orders/{externalOrderNo}/cancel")
    public ApiResponse<OrderPoolService.PushReceipt> cancelOrder(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalOrderNo,
            @RequestBody(required = false) String rawBody) {
        IntegrationConnection conn = auth(appKey, timestamp, signature,
                rawBody == null ? "" : rawBody);
        return ApiResponse.ok(poolService.cancel(conn, externalOrderNo,
                "integration:" + conn.getSourceSystemCode()));
    }

    /** 状态回查（回传双通道之拉取面）：只报已确认事实。 */
    @GetMapping("/orders/{externalOrderNo}")
    public ApiResponse<OrderPoolService.OrderStatusView> orderStatus(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalOrderNo) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, "");
        return ApiResponse.ok(poolService.statusOf(conn, externalOrderNo));
    }

    /** 费用明细拉取（回传双通道之拉取面）：已计费/已出账出库费用单应收明细。 */
    @GetMapping("/orders/{externalOrderNo}/fees")
    public ApiResponse<List<OrderPoolService.FeeDetailView>> orderFees(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalOrderNo) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, "");
        return ApiResponse.ok(poolService.feeDetailsOf(conn, externalOrderNo));
    }

    /** 库存查询：正品可用口径 + 数据时间标注。 */
    @GetMapping("/inventory")
    public ApiResponse<List<OrderPoolService.InventoryView>> inventory(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestParam String warehouseCode,
            @RequestParam List<String> skus) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, "");
        return ApiResponse.ok(poolService.queryInventory(conn, warehouseCode, skus));
    }

    // ------------------------------------------------------------ 预报推单（盘点 A2）

    /** 入库预报推单摄入：进预报池，重复推单返回原单（duplicate=true）。 */
    @PostMapping("/inbound-forecasts")
    public ApiResponse<ForecastPoolService.ForecastReceipt> pushInboundForecast(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody String rawBody) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, rawBody);
        ForecastPoolService.InboundForecastCommand cmd;
        try {
            cmd = objectMapper.readValue(rawBody,
                    ForecastPoolService.InboundForecastCommand.class);
        } catch (Exception e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "预报推单报文不是合法 JSON 或字段类型不符: " + e.getMessage());
        }
        return ApiResponse.ok(forecastPoolService.pushInbound(conn, cmd, rawBody));
    }

    /** 退件预报推单摄入：进预报池（服务商退件无推单入口，结构化拒绝）。 */
    @PostMapping("/return-forecasts")
    public ApiResponse<ForecastPoolService.ForecastReceipt> pushReturnForecast(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestBody String rawBody) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, rawBody);
        ForecastPoolService.ReturnForecastCommand cmd;
        try {
            cmd = objectMapper.readValue(rawBody,
                    ForecastPoolService.ReturnForecastCommand.class);
        } catch (Exception e) {
            throw new BizException(ErrorCode.VALIDATION_FAILED,
                    "预报推单报文不是合法 JSON 或字段类型不符: " + e.getMessage());
        }
        return ApiResponse.ok(forecastPoolService.pushReturn(conn, cmd, rawBody));
    }

    /** 入库预报状态回查：池状态 + 核心入库单状态，只报已确认事实。 */
    @GetMapping("/inbound-forecasts/{externalForecastNo}")
    public ApiResponse<ForecastPoolService.ForecastStatusView> inboundForecastStatus(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalForecastNo) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, "");
        return ApiResponse.ok(forecastPoolService.statusOf(conn,
                ForecastPoolEntry.ForecastType.INBOUND, externalForecastNo));
    }

    /** 退件预报状态回查：池状态 + 核心退件单状态/到仓状态。 */
    @GetMapping("/return-forecasts/{externalForecastNo}")
    public ApiResponse<ForecastPoolService.ForecastStatusView> returnForecastStatus(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalForecastNo) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, "");
        return ApiResponse.ok(forecastPoolService.statusOf(conn,
                ForecastPoolEntry.ForecastType.RETURN, externalForecastNo));
    }

    /** 入库预报取消：池内直接取消，已放行到仓前连带取消入库单。 */
    @PostMapping("/inbound-forecasts/{externalForecastNo}/cancel")
    public ApiResponse<ForecastPoolService.ForecastReceipt> cancelInboundForecast(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalForecastNo,
            @RequestBody(required = false) String rawBody) {
        IntegrationConnection conn = auth(appKey, timestamp, signature,
                rawBody == null ? "" : rawBody);
        return ApiResponse.ok(forecastPoolService.cancel(conn,
                ForecastPoolEntry.ForecastType.INBOUND, externalForecastNo,
                "integration:" + conn.getSourceSystemCode()));
    }

    /** 退件预报取消：池内直接取消，已建退件单明示拒绝。 */
    @PostMapping("/return-forecasts/{externalForecastNo}/cancel")
    public ApiResponse<ForecastPoolService.ForecastReceipt> cancelReturnForecast(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalForecastNo,
            @RequestBody(required = false) String rawBody) {
        IntegrationConnection conn = auth(appKey, timestamp, signature,
                rawBody == null ? "" : rawBody);
        return ApiResponse.ok(forecastPoolService.cancel(conn,
                ForecastPoolEntry.ForecastType.RETURN, externalForecastNo,
                "integration:" + conn.getSourceSystemCode()));
    }
    /** 入库预报费用明细拉取（§108 双通道之拉取面）：已计费/已出账应收明细。 */
    @GetMapping("/inbound-forecasts/{externalForecastNo}/fees")
    public ApiResponse<List<OrderPoolService.FeeDetailView>> inboundForecastFees(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalForecastNo) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, "");
        return ApiResponse.ok(forecastPoolService.feeDetailsOf(conn,
                ForecastPoolEntry.ForecastType.INBOUND, externalForecastNo));
    }

    /** 退件预报费用明细拉取（§108 双通道之拉取面）：已计费/已出账应收明细。 */
    @GetMapping("/return-forecasts/{externalForecastNo}/fees")
    public ApiResponse<List<OrderPoolService.FeeDetailView>> returnForecastFees(
            @RequestHeader(value = "X-App-Key", required = false) String appKey,
            @RequestHeader(value = "X-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @PathVariable String externalForecastNo) {
        IntegrationConnection conn = auth(appKey, timestamp, signature, "");
        return ApiResponse.ok(forecastPoolService.feeDetailsOf(conn,
                ForecastPoolEntry.ForecastType.RETURN, externalForecastNo));
    }

}
