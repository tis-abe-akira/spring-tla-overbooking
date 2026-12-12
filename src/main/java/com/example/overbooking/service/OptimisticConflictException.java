package com.example.overbooking.service;

final class OptimisticConflictException extends RuntimeException {
    OptimisticConflictException() {
        super(null, null, false, false);
    }
}
