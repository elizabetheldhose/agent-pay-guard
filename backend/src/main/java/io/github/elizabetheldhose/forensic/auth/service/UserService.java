package io.github.elizabetheldhose.forensic.auth.service;

import io.github.elizabetheldhose.forensic.auth.dto.AddressDto;
import io.github.elizabetheldhose.forensic.auth.dto.AuthRequests.NewAddress;
import io.github.elizabetheldhose.forensic.auth.dto.AuthRequests.ProfileUpdate;
import io.github.elizabetheldhose.forensic.auth.dto.UserDto;
import io.github.elizabetheldhose.forensic.auth.otp.PhoneNumbers;
import io.github.elizabetheldhose.forensic.auth.user.UserRepository;
import io.github.elizabetheldhose.forensic.auth.user.UserRepository.AddressRow;
import io.github.elizabetheldhose.forensic.auth.user.UserRepository.UserRow;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

@Service
public class UserService {
    private final UserRepository users;
    private final Clock clock;

    public UserService(UserRepository users, Clock clock) {
        this.users = users;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public UserDto get(long userId) {
        return toDto(users.findById(userId).orElseThrow(NotSignedInException::new));
    }

    @Transactional
    public UserDto updateProfile(long userId, ProfileUpdate update) {
        String email = update.email() == null || update.email().isBlank() ? null : update.email().trim();
        UserRow row = users.updateProfile(userId, update.name().trim(), email)
                .orElseThrow(NotSignedInException::new);
        return toDto(row);
    }

    @Transactional
    public AddressDto addAddress(long userId, NewAddress address) {
        return toDto(users.insertAddress(userId, address.label().name(), address.line1().trim(),
                address.city().trim(), address.pincode(), clock.instant()));
    }

    private UserDto toDto(UserRow row) {
        return new UserDto(row.id(), PhoneNumbers.mask(row.phoneE164()), row.name(), row.email(),
                users.findAddresses(row.id()).stream().map(UserService::toDto).toList());
    }

    private static AddressDto toDto(AddressRow row) {
        return new AddressDto(row.id(), row.label(), row.line1(), row.city(), row.pincode());
    }
}
