package com.uniscrcpy.adapter.ios.quicktime;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * 扫描 iPhone mirroring 服务端口 + QuickTime PING 测试。
 * 使用 JDK 26 UnixDomainSocket + usbmuxd 协议。
 */
public class QtUsbmuxScanner {

    // 常见 mirroring 端口候选
    static final int[] CANDIDATE_PORTS = {
            7999,   // AirPlay mirroring (HTTP)
            7998,   // Alternative AirPlay
            52202,  // Lockdown
    };

    public static void main(String[] args) throws Exception {
        System.out.println("=== QuickTime Port Scanner via usbmuxd ===\n");

        UsbmuxClient client = new UsbmuxClient();
        client.connect();
        System.out.println("✅ usbmuxd VersionExchange OK");

        client.listen();
        System.out.println("✅ usbmuxd Listen OK");

        var devices = client.listDevices();
        System.out.println("📋 ListDevices returned " + devices.size() + " device(s)");

        UsbmuxClient.DeviceInfo dev;
        if (devices.isEmpty()) {
            System.out.println("   ListDevices empty → waiting for DeviceAttached event...");
            dev = client.waitDeviceAttached(5000);
            if (dev == null) {
                System.out.println("❌ No devices found (tried ListDevices + 5s waitDeviceAttached)");
                System.exit(1);
            }
        } else {
            dev = devices.get(0);
        }
        System.out.println("📱 Device: " + dev + "\n");
        client.close();

        boolean found = false;
        for (int port : CANDIDATE_PORTS) {
            UsbmuxClient c2 = new UsbmuxClient();
            try {
                c2.connect();
                c2.connectPort(dev.deviceID, port);
                System.out.printf("  ✅ Port %d CONNECTED!%n", port);
                found = true;
                testPing(c2);
                c2.close();
            } catch (Exception e) {
                c2.close();
            }
        }

        if (!found) {
            System.out.println("\n❌ No service ports connectable.");
        }
    }

    static void testPing(UsbmuxClient c) throws Exception {
        // QuickTime PING 帧（简化版）
        // [4B LE len=20][4B LE ping magic=0x70696E67][8B zeros][4B LE zeros]
        byte[] ping = new byte[20];
        ByteBuffer bb = ByteBuffer.wrap(ping).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(20);
        bb.putInt(0x70696E67);
        bb.putLong(0xDEADBEEFL);
        c.writeFrame(ping);
        System.out.println("     📤 PING sent (20B)");

        // 读响应（2s 超时）
        try {
            byte[] resp = c.readFrame();
            if (resp != null && resp.length > 4) {
                int magic = ByteBuffer.wrap(resp, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                String name = switch (magic) {
                    case 0x72706C79 -> "RPLY";
                    case 0x73796E63 -> "SYNC";
                    case 0x6173796E -> "ASYN";
                    default -> String.format("0x%08X", magic);
                };
                System.out.printf("     📦 Response! len=%d magic=%s%n", resp.length, name);
                if (magic == 0x72706C79) {
                    System.out.println("     🎉🎉🎉 iPhone QuickTime protocol confirmed!");
                }
            }
        } catch (Exception e) {
            System.out.println("     ⏱️  Read failed: " + e.getMessage());
        }
    }
}
