package com.uniscrcpy.adapter.ios.pair;

import com.uniscrcpy.adapter.ios.crypto.IosKeys;

/**
 * AirPlay /pair-setup（真机裸二进制协议，2026-11-29 抓包实锤）。
 *
 * <p>协议事实（UxPlay raop_handler_pairsetup，非 PIN 模式）：请求 body = 32B
 * 客户端 Ed25519 裸公钥；响应 = 32B 接收端 Ed25519 裸公钥（Content-Type:
 * application/octet-stream）。无 SRP、无 TLV8——旧版 HAP TLV8+SRP 实现是
 * 错误假设，已废弃（Srp6a/Tlv8 保留为独立加密原语）。</p>
 *
 * @Author: taxiao
 * Github: https://github.com/taxiao213
 */
public final class PairSetupHandler {

    private final IosKeys identity;

    public PairSetupHandler(IosKeys identity) {
        this.identity = identity;
    }

    /** 处理 /pair-setup：32B 客户端 Ed25519 裸公钥 → 32B 接收端裸公钥。 */
    public byte[] handle(byte[] body) {
        if (body == null || body.length != 32) {
            throw new IllegalArgumentException(
                    "pair-setup body must be 32B ed25519 pubkey, got "
                            + (body == null ? "null" : body.length));
        }
        // 客户端长期公钥（LTPK）记录：由调用方注册（此处在响应前不做校验）
        return identity.publicKeyRaw();
    }

    /** 透传客户端公钥给上层（注册配对用）。 */
    public byte[] clientLtpk(byte[] body) {
        if (body == null || body.length != 32) {
            throw new IllegalArgumentException("body must be 32B");
        }
        return body.clone();
    }
}
