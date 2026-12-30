package com.fleexspace.integration.adapters.lingxing;

import java.util.Map;

/** 报文级模拟器：dummy 数据回放领星 OMS v1 形态响应，不接真实账号（SIM ≠ 真实联通）。 */
public class SimulatedLingxingTransport implements LingxingTransport {

    private String lastUrl;
    private String lastBody;

    public String lastUrl() { return lastUrl; }
    public String lastBody() { return lastBody; }

    @Override
    public String postJson(String url, Map<String, String> headers, String jsonBody) {
        this.lastUrl = url;
        this.lastBody = jsonBody;
        if (url.endsWith("/outboundOrder/detail")) {
            return """
                {"code":0,"message":"success","data":{
                  "outboundOrderNo":"OBS-DUMMY-1","referenceNo":"REF-DUMMY-1",
                  "customerCode":"CUST-DUMMY","warehouseCode":"WH-DUMMY","channelCode":"USPS",
                  "declaredAmount":19.99,"currency":"USD",
                  "receiver":{"name":"Dummy Receiver","country":"US","state":"CA",
                    "city":"Los Angeles","address":"1 Dummy St","zipCode":"90001"},
                  "items":[{"sku":"SKU-DUMMY","qty":2,"productName":"Dummy Product","declaredPrice":9.99}]
                }}""";
        }
        if (url.endsWith("/outboundOrder/page")) {
            return """
                {"code":0,"message":"success","data":{"total":2,"records":[
                  {"outboundOrderNo":"OBS-DUMMY-1","referenceNo":"REF-DUMMY-1","items":[]},
                  {"outboundOrderNo":"OBS-DUMMY-2","referenceNo":"REF-DUMMY-2","items":[]}
                ]}}""";
        }
        if (url.endsWith("/fee/page")) {
            return """
                {"code":0,"message":"success","data":{"total":3,"records":[
                  {"outboundOrderNo":"OBS-DUMMY-1","referenceNo":"REF-DUMMY-1",
                   "feeType":"FREIGHT","amount":12.50,"currency":"USD"},
                  {"outboundOrderNo":"OBS-DUMMY-2","referenceNo":"REF-DUMMY-2",
                   "feeType":"HANDLING","amount":1.20,"currency":"USD"},
                  {"feeType":"FREIGHT","amount":9.99,"currency":"USD"}
                ]}}""";
        }
        return "{\"code\":404,\"message\":\"unknown path\"}";
    }
}
