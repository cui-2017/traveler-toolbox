package com.cui.gate;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 通知上的按钮：不用打开 App 就能续时 / 结束本次会话。
 * 「结束」要顺手撤掉通知（会话没了，通知也不该留着）；
 * 「＋5 分钟」绝不能撤通知——计时还在跑，通知就是它唯一的显示形态。
 */
public class EndActionReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (GateService.ACTION_EXTEND.equals(action)) {
            GateService.extendFromUi(5);      // 服务已被杀时这里是空操作，通知继续留着
            return;
        }
        // 默认按「结束」处理（ACTION_END，以及任何没带 action 的兜底）
        GateService.endFromUi();
        // 服务可能已被系统杀掉，此时 endFromUi 什么都不做，但通知必须撤掉
        GateService.cancelNotification(context);
    }
}
