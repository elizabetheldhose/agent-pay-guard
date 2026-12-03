package io.github.elizabetheldhose.forensic.auth.otp;

import java.util.regex.Pattern;

/** Indian mobile numbers in E.164 form: {@code +91} then 10 digits starting 6-9. */
public final class PhoneNumbers {
    public static final String E164_INDIA_MOBILE = "^\\+91[6-9][0-9]{9}$";
    private static final Pattern PATTERN = Pattern.compile(E164_INDIA_MOBILE);

    private PhoneNumbers() {
    }

    public static boolean isValid(String phone) {
        return phone != null && PATTERN.matcher(phone).matches();
    }

    /** {@code +919845122107 → +91•••••22107}. Safe for logs and API responses. */
    public static String mask(String phone) {
        if (phone == null) {
            return null; // a demo user has no phone number
        }
        if (!isValid(phone)) {
            return "+91•••••?????";
        }
        return "+91•••••" + phone.substring(phone.length() - 5);
    }
}
