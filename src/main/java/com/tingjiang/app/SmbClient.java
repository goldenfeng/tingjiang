package com.tingjiang.app.player;

import java.util.Properties;

import jcifs.CIFSContext;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.NtlmPasswordAuthenticator;

/** 构造 SMB 连接上下文：统一超时设置，避免 NAS 掉线时一直卡住。 */
final class SmbClient {

    private SmbClient() {
    }

    static CIFSContext context(String user, String pass) throws Exception {
        Properties props = new Properties();
        // 建连 10s、读写 30s：默认值下 NAS 一掉线就要等好几分钟
        props.setProperty("jcifs.smb.client.connTimeout", "10000");
        props.setProperty("jcifs.smb.client.responseTimeout", "30000");
        props.setProperty("jcifs.smb.client.soTimeout", "35000");
        // 允许 SMB2/3（现代 Windows/NAS 通常关掉了 SMB1）；服务端只支持 SMB1 时仍可回退。
        // 注意：jcifs-ng 的枚举名没有下划线，是 SMB1 / SMB202 / SMB210 / SMB300 / SMB302 / SMB311，
        // 写成 "SMB3_11" 会在运行时抛 No enum constant。
        props.setProperty("jcifs.smb.client.minVersion", "SMB1");
        props.setProperty("jcifs.smb.client.maxVersion", "SMB311");
        BaseContext base = new BaseContext(new PropertyConfiguration(props));
        String u = user == null ? "" : user.trim();
        if (u.isEmpty()) {
            return base.withAnonymousCredentials();
        }
        return base.withCredentials(new NtlmPasswordAuthenticator("", u, pass == null ? "" : pass));
    }
}
