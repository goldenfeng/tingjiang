package com.tingjiang.app.player;

import android.media.MediaDataSource;
import android.util.Log;
import java.io.IOException;
import jcifs.smb.SmbFile;
import jcifs.smb.SmbRandomAccessFile;

/* loaded from: classes.dex */
public class SmbMediaDataSource extends MediaDataSource {
    private static final String TAG = "TJSmbSrc";
    private volatile boolean closed;
    private final SmbRandomAccessFile raf;
    private final long size;

    public SmbMediaDataSource(String str, String str2, String str3) throws Exception {
        SmbFile smbFile = new SmbFile(str, SmbClient.context(str2, str3));
        if (!smbFile.exists()) {
            throw new IOException("SMB 文件不存在: " + str);
        }
        long length = smbFile.length();
        this.size = length;
        this.raf = smbFile.openRandomAccess("r");
        Log.i(TAG, "opened " + str + " size=" + length);
    }

    @Override // android.media.MediaDataSource
    public int readAt(long j, byte[] bArr, int i, int i2) throws IOException {
        int i3 = -1;
        if (this.closed || j < 0) {
            return -1;
        }
        long j2 = this.size;
        if (j >= j2) {
            return -1;
        }
        if (i2 <= 0) {
            return 0;
        }
        int min = (int) Math.min(i2, j2 - j);
        try {
            synchronized (this) {
                this.raf.seek(j);
                int read = this.raf.read(bArr, i, min);
                // read==0 表示这次没读到数据，不是 EOF；返回 -1 会让 MediaPlayer 误判文件结束
                if (read >= 0) {
                    i3 = read;
                }
            }
            return i3;
        } catch (Exception e) {
            Log.w(TAG, "readAt fail @ " + j + " : " + e.getMessage());
            throw new IOException("SMB read fail", e);
        }
    }

    @Override // android.media.MediaDataSource
    public long getSize() {
        return this.size;
    }

    @Override // java.io.Closeable, java.lang.AutoCloseable
    public void close() throws IOException {
        this.closed = true;
        try {
            synchronized (this) {
                this.raf.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "close fail: " + e.getMessage());
        }
    }
}
