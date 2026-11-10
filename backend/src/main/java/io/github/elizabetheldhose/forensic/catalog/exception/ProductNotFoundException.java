package io.github.elizabetheldhose.forensic.catalog.exception;

public class ProductNotFoundException extends RuntimeException {
    public ProductNotFoundException(String slug) {
        super("No active product exists with slug '" + slug + "'.");
    }
}
