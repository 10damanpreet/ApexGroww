package com.apexpulse.market.model;

/** Scheduled NSE/BSE trading holiday entry. */
public record NseHoliday(
        String holidayDate,
        String description
) {
}
