package com.uniscrcpy.adapter.ios.quicktime;

import java.io.Closeable;
import java.io.IOException;

/**
 * QuickTime USB 访问层接口。
 * macOS 上通过 libusb 直接访问 bulk endpoints（需先发送 Control(0x40, 0x52, 0x00, 0x02) 启用隐藏 QT 配置）。
 * 这个接口先定义好契约，具体实现（libusb/JNA/原生）之后填。
 *
 * @author taxiao
 */
public interface QtUsbAdapter extends Closeable {

    /** 是否支持 QuickTime 协议（设备 + libusb 都就绪）。 */
    boolean isAvailable();

    /** 启用设备的隐藏 QuickTime USB 配置（设备会断开重连）。 */
    boolean enableQtConfig(String usbSerial) throws IOException;

    /** 获取 USB bulk 端点的读写器。 */
    BulkEndpoint openBulkEndpoints(String usbSerial) throws IOException;

    @Override
    default void close() { release(); }

    void release();

    /** QuickTime bulk 端点的字节流接口。 */
    interface BulkEndpoint extends AutoCloseable {
        /** 读取一个完整帧（按 QuickTime 协议格式：[4B len][payload]）。阻塞直到读到完整帧或 EOF。 */
        byte[] readFrame() throws IOException;

        /** 按 QuickTime 协议格式写入一帧（自动写 4B LE length header + payload）。 */
        void writeFrame(byte[] payload) throws IOException;

        void clearFeature() throws IOException;

        @Override
        void close() throws IOException;
    }

    /** macOS 系统原生实现（用 JNA 调用 libusb）。 */
    final class Native implements QtUsbAdapter {
        private boolean available;
        private Object jnaUsbContext; // 占位，实际用 JNA UsbContext

        public Native() {
            available = checkLibusb();
        }

        private boolean checkLibusb() {
            try {
                System.loadLibrary("usb");
                return true;
            } catch (UnsatisfiedLinkError e) {
                return false;
            }
        }

        @Override public boolean isAvailable() { return available; }

        @Override public boolean enableQtConfig(String usbSerial) throws IOException {
            throw new UnsupportedOperationException("libusb JNA path not yet implemented");
        }

        @Override public BulkEndpoint openBulkEndpoints(String usbSerial) throws IOException {
            throw new UnsupportedOperationException("libusb JNA path not yet implemented");
        }

        @Override public void release() {}
    }

    /** Stub — 没有 USB 层时的降级，用于协议层单测。 */
    final class Stub implements QtUsbAdapter {
        @Override public boolean isAvailable() { return false; }
        @Override public boolean enableQtConfig(String s) { return false; }
        @Override public BulkEndpoint openBulkEndpoints(String s) { return null; }
        @Override public void release() {}
    }
}
