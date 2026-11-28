package com.apexpulse.market;

import com.apexpulse.market.model.Asset;
import com.apexpulse.market.model.PriceTick;
import com.apexpulse.market.model.Stock;
import com.apexpulse.market.model.StockSnapshot;
import com.apexpulse.market.model.Tradable;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StockAndModelTest {

    @Test
    void stockFollowsOopHierarchyAndMaintainsBoundedOhlcHistory() {
        Stock stock = new Stock(
                "nvda",
                "NVIDIA Corp.",
                "Technology",
                new BigDecimal("140.00"),
                new BigDecimal("135.00"),
                new BigDecimal("136.00"),
                new BigDecimal("142.00"),
                new BigDecimal("134.50"),
                50_000L,
                0.02,
                0.0002,
                3400.0,
                Instant.now()
        );

        assertInstanceOf(Asset.class, stock);
        assertInstanceOf(Tradable.class, stock);
        assertEquals("NVDA", stock.getSymbol());

        for (int i = 1; i <= 210; i++) {
            BigDecimal next = new BigDecimal("140.00").add(BigDecimal.valueOf(i * 0.10));
            stock.applySimulatedTick(next, 250L, Instant.now());
        }

        List<PriceTick> history = stock.getPriceHistorySnapshot();
        assertEquals(Stock.MAX_HISTORY_TICKS, history.size());

        StockSnapshot snap = stock.snapshot();
        assertEquals(new BigDecimal("161.00"), snap.currentPrice());
        assertEquals(new BigDecimal("161.00"), snap.dayHigh());
        assertEquals(50_000L + (210L * 250L), snap.volume());
        assertTrue(snap.bidPrice().compareTo(snap.askPrice()) < 0);
        assertEquals(32, snap.sparkline().size());
    }

    @Test
    void invalidStockArgumentsThrowIllegalArgumentException() {
        assertThrows(IllegalArgumentException.class, () ->
                new Stock(" ", "Invalid", "Tech", BigDecimal.TEN, BigDecimal.TEN,
                        BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 0, 0.01, 0.0, 10.0, Instant.now()));
        assertThrows(IllegalArgumentException.class, () ->
                new Stock("BAD", "Invalid", "Tech", BigDecimal.ZERO, BigDecimal.TEN,
                        BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 0, 0.01, 0.0, 10.0, Instant.now()));
    }
}
