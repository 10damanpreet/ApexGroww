package com.apexpulse.market.security;

/**
 * Abstraction over OTP delivery channels (SMS gateway, mock sandbox, email) enforcing
 * 2-factor confirmation on mobile onboarding and sensitive cash withdrawals.
 */
public interface OtpProvider {
    record OtpIssueResult(
            String challengeId,
            String maskedTarget,
            String sandboxHint,
            long expiresInSeconds
    ) {
    }

    OtpIssueResult issueOtp(String targetPhoneOrKey, String purpose);

    boolean verifyOtp(String challengeId, String code, String purpose);
}
