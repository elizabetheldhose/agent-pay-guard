package io.github.elizabetheldhose.forensic.auth.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Response of a successful {@code POST /api/auth/otp/verify}. */
public record SignInResponse(UserDto user, @JsonProperty("isNewUser") boolean isNewUser, CartMergeDto cartMerge) {

    public record CartMergeDto(boolean merged, int linesAdded, int linesCapped) {}
}
