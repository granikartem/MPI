package com.karavany.common.health;

import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MongoTimeoutConfigTest {

    @Test
    void boundsAuxiliaryStoreWaitsEvenWithExternalConnectionUri() {
        var builder = MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString("mongodb://localhost:27017/karavany"));
        new MongoTimeoutConfig().mongoTimeouts(3000, 15000).customize(builder);
        var settings = builder.build();

        assertEquals(3000, settings.getClusterSettings().getServerSelectionTimeout(TimeUnit.MILLISECONDS));
        assertEquals(3000, settings.getSocketSettings().getConnectTimeout(TimeUnit.MILLISECONDS));
        assertEquals(15000, settings.getSocketSettings().getReadTimeout(TimeUnit.MILLISECONDS));
        assertEquals(3000, settings.getConnectionPoolSettings().getMaxWaitTime(TimeUnit.MILLISECONDS));
    }

    @Test
    void rejectsUnlimitedTimeout() {
        assertThrows(IllegalArgumentException.class, () -> new MongoTimeoutConfig().mongoTimeouts(0, 15000));
    }
}

