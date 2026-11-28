package com.apexpulse.market.model;

/** Real-world financial news item for a company or market index. */
public record CompanyNewsItem(
        String title,
        String source,
        String publishedAt,
        String link
) {
}
