package me.zhanghai.android.files.fileaction;

import android.os.ParcelFileDescriptor;

interface IShizukuApkInstallService {
    String installApks(in ParcelFileDescriptor[] apkFds, in String[] apkNames, in long[] apkSizes);
}
