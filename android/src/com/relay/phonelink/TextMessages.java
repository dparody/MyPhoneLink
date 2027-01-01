package com.relay.phonelink;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.telephony.SmsManager;
import android.telephony.SubscriptionManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

final class TextMessages {
    private TextMessages() {}

    static void send(Context context, String number, String body) throws Exception {
        if (!number.matches("\\+?[0-9(). -]{1,45}") || !number.matches(".*[0-9].*")
                || body.trim().isEmpty() || body.length() > 2000)
            throw new IOException("Enter a phone number and an SMS of up to 2,000 characters");
        String destination = number.replaceAll("[(). -]", "");
        int subscription = SmsManager.getDefaultSmsSubscriptionId();
        if (!SubscriptionManager.isValidSubscriptionId(subscription))
            throw new IOException("Choose a default SIM for SMS in Android settings");
        SmsManager sms = Build.VERSION.SDK_INT >= 31
                ? context.getSystemService(SmsManager.class).createForSubscriptionId(subscription)
                : SmsManager.getSmsManagerForSubscriptionId(subscription);
        ArrayList<String> parts = sms.divideMessage(body);
        String action = context.getPackageName() + ".SMS_SENT." + UUID.randomUUID();
        CountDownLatch sent = new CountDownLatch(parts.size());
        AtomicInteger failure = new AtomicInteger(Activity.RESULT_OK);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                if (!action.equals(intent.getAction())) return;
                if (getResultCode() != Activity.RESULT_OK) failure.set(getResultCode());
                sent.countDown();
            }
        };
        IntentFilter filter = new IntentFilter(action);
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(receiver, filter);
        var receipts = new ArrayList<PendingIntent>();
        try {
            for (int i = 0; i < parts.size(); i++) {
                receipts.add(PendingIntent.getBroadcast(context, i, new Intent(action).setPackage(context.getPackageName()),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT));
            }
            if (parts.size() == 1) sms.sendTextMessage(destination, null, body, receipts.get(0), null);
            else sms.sendMultipartTextMessage(destination, null, parts, receipts, null);
            if (!sent.await(40, TimeUnit.SECONDS))
                throw new IOException("Android has not confirmed sending this SMS. Check the phone before retrying.");
            if (failure.get() != Activity.RESULT_OK)
                throw new IOException("Android reported an SMS sending error (" + failure.get() + "). Check the phone before retrying.");
        } finally {
            for (PendingIntent receipt : receipts) receipt.cancel();
            context.unregisterReceiver(receiver);
        }
    }
}
