package com.apexpulse.market.io;

import com.apexpulse.market.model.AlertNotification;
import com.apexpulse.market.model.PriceAlert;
import com.apexpulse.market.model.UserAccount;

import java.util.List;

/** Abstraction for dispatching price-alert notifications when users are offline (Email / Web Push). */
public interface AlertNotifier {
    void dispatchOfflineAlert(UserAccount user, PriceAlert alert);

    List<AlertNotification> getNotificationsForUser(long userId, int limit);

    List<AlertNotification> getAllNotifications(int limit);

    void registerPushSubscription(long userId, String endpoint);
}
