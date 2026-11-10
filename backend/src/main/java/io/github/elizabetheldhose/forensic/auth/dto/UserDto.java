package io.github.elizabetheldhose.forensic.auth.dto;

import java.util.List;

/** The signed-in shopper. The phone is only ever returned masked. */
public record UserDto(long id, String phoneMasked, String name, String email, List<AddressDto> addresses) {
}
