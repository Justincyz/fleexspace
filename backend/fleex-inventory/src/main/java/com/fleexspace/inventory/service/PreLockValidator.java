package com.fleexspace.inventory.service;

/**
 * 锁定前校验钩子（复核 F1，规格 §5.2）：出库链在 OMS→WMS 同步环节先跑校验
 * （分区匹配、称重段校验、地址/渠道合法性等，由调用方实现），校验通过才允许锁定。
 * 校验失败抛 BizException，锁定动作不得发生——校验与锁定的先后在 API 形态上定死。
 */
@FunctionalInterface
public interface PreLockValidator {

    /** 校验不通过时抛 BizException（如 VALIDATION_FAILED）。 */
    void validate();
}
