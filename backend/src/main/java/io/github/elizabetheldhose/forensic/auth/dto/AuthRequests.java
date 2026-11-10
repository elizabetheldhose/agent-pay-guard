package io.github.elizabetheldhose.forensic.auth.dto;

import io.github.elizabetheldhose.forensic.auth.otp.PhoneNumbers;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Request bodies for the auth and profile endpoints. */
public final class AuthRequests {
    private static final String PHONE_MESSAGE = "Enter a valid Indian mobile number.";

    private AuthRequests() {
    }

    public record OtpRequest(
            @NotNull(message = PHONE_MESSAGE) @Pattern(regexp = PhoneNumbers.E164_INDIA_MOBILE, message = PHONE_MESSAGE)
            String phone) {
    }

    public record OtpVerify(
            @NotNull(message = PHONE_MESSAGE) @Pattern(regexp = PhoneNumbers.E164_INDIA_MOBILE, message = PHONE_MESSAGE)
            String phone,
            @NotNull(message = "Enter the 6-digit code.") @Pattern(regexp = "^[0-9]{6}$", message = "Enter the 6-digit code.")
            String code) {
    }

    /** Sets both fields; an absent or blank email clears it. */
    public record ProfileUpdate(
            @NotBlank(message = "Enter your name.") @Size(max = 80, message = "Name must be at most 80 characters.")
            String name,
            @Email(message = "Enter a valid email address.") @Size(max = 254, message = "Email must be at most 254 characters.")
            String email) {
    }

    public enum AddressLabel { HOME, WORK, OTHER }

    public record NewAddress(
            @NotNull(message = "Choose Home, Work or Other.") AddressLabel label,
            @NotBlank(message = "Enter the address.") @Size(max = 200, message = "Address must be at most 200 characters.")
            String line1,
            @NotBlank(message = "Enter the city.") @Size(max = 80, message = "City must be at most 80 characters.")
            String city,
            @NotNull(message = "Enter a 6-digit pincode.") @Pattern(regexp = "^[1-9][0-9]{5}$", message = "Enter a 6-digit pincode.")
            String pincode) {
    }
}
