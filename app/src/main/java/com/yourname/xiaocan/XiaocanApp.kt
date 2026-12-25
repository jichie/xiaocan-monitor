package com.yourname.xiaocan

import android.app.Application
import com.yourname.xiaocan.service.NotificationHelper
import com.yourname.xiaocan.service.VoucherDeadlineReminder

class XiaocanApp : Application() {
    override fun onCreate() {
        super.onCreate()
        NotificationHelper(this).createChannels()
        // 凭证截止提醒常驻协程：监控服务未开启、App 进程存活时也能提醒
        VoucherDeadlineReminder.ensureRunning(this)
    }
}
