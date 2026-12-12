package com.example.overbooking.guarded;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;

import com.example.overbooking.guarded.domain.ApplicantTier;
import com.example.overbooking.guarded.exception.DomainException;
import com.example.overbooking.guarded.exception.DuplicateReservationException;
import com.example.overbooking.guarded.exception.EventCapacityExceededException;
import com.example.overbooking.guarded.exception.EventNotFoundException;
import com.example.overbooking.guarded.exception.OptimisticLockConflictException;
import com.example.overbooking.guarded.exception.OverbookingErrorCode;
import com.example.overbooking.guarded.exception.ReservationAlreadyCancelledException;
import com.example.overbooking.guarded.exception.ReservationNotFoundException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.http.HttpStatus;

class ErrorCatalogUnitTest {

    private static final class TestDomainException extends DomainException {
        TestDomainException(OverbookingErrorCode errorCode, String fallbackMessage, Object... messageArgs) {
            super(errorCode, fallbackMessage, messageArgs);
        }
    }

    @Test
    void everyErrorCodeHasUniqueMetadataExpectedStatusAndLogLevel() {
        Set<String> codes = new HashSet<>();
        Set<URI> problemTypes = new HashSet<>();
        Set<String> messageKeys = new HashSet<>();

        for (OverbookingErrorCode errorCode : OverbookingErrorCode.values()) {
            assertThat(errorCode.code()).isNotBlank().matches("^[A-Z0-9_]+$");
            assertThat(codes.add(errorCode.code())).isTrue();

            assertThat(errorCode.problemType()).isNotNull();
            assertThat(errorCode.problemType().getScheme()).isEqualTo("urn");
            assertThat(problemTypes.add(errorCode.problemType())).isTrue();

            assertThat(errorCode.messageKey()).isNotBlank().startsWith("error.overbooking.");
            assertThat(messageKeys.add(errorCode.messageKey())).isTrue();

            assertThat(errorCode.titleKey()).isEqualTo(errorCode.messageKey() + ".title");
            assertThat(errorCode.detailKey()).isEqualTo(errorCode.messageKey() + ".detail");

            assertThat(errorCode.httpStatus().is4xxClientError()).isTrue();
            assertThat(errorCode.httpStatus()).isEqualTo(expectedHttpStatus(errorCode));

            assertThat(errorCode.logLevel()).isNotNull();
            if (errorCode == OverbookingErrorCode.EVENT_CAPACITY_EXCEEDED) {
                assertThat(errorCode.logLevel()).isEqualTo(Level.INFO);
            } else {
                assertThat(errorCode.logLevel()).isEqualTo(Level.WARN);
            }
        }

        assertThat(OverbookingErrorCode.values()).hasSize(7);
    }

    @Test
    void everyErrorCodeResolvesLocalizedJapaneseAndEnglishMessages() {
        ResourceBundleMessageSource messageSource = new ResourceBundleMessageSource();
        messageSource.setBasename("messages");
        messageSource.setDefaultEncoding(StandardCharsets.UTF_8.name());
        messageSource.setFallbackToSystemLocale(false);

        for (OverbookingErrorCode errorCode : OverbookingErrorCode.values()) {
            String jaTitle = messageSource.getMessage(errorCode.titleKey(), null, Locale.JAPANESE);
            String enTitle = messageSource.getMessage(errorCode.titleKey(), null, Locale.ENGLISH);

            assertThat(jaTitle).isNotBlank();
            assertThat(enTitle).isNotBlank();
            assertThat(jaTitle).isNotEqualTo(enTitle);

            Object[] args = sampleArgs(errorCode);
            String jaDetail = messageSource.getMessage(errorCode.detailKey(), args, Locale.JAPANESE);
            String enDetail = messageSource.getMessage(errorCode.detailKey(), args, Locale.ENGLISH);

            assertThat(jaDetail)
                    .isNotBlank()
                    .doesNotContain("{0}", "{1}", "{2}")
                    .isNotEqualTo(enDetail);
            assertThat(enDetail).isNotBlank().doesNotContain("{0}", "{1}", "{2}");

            for (String expectedFragment : expectedFormattedFragments(errorCode)) {
                assertThat(jaDetail).contains(expectedFragment);
                assertThat(enDetail).contains(expectedFragment);
            }

            if (errorCode == OverbookingErrorCode.DUPLICATE_RESERVATION) {
                assertThat(enDetail).contains("'Alice'");
                assertThat(jaDetail).contains("「Alice」");
            }
        }
    }

    @Test
    void concreteDomainExceptionsExposeErrorCodeArgsFallbackAndDefensiveCopies() {
        EventNotFoundException notFound = new EventNotFoundException(42L);
        assertThat(notFound.getErrorCode()).isEqualTo(OverbookingErrorCode.EVENT_NOT_FOUND);
        assertThat(notFound.getMessageArgs()).containsExactly(42L);
        assertThat(notFound.getMessage()).isEqualTo("Event 42 was not found.");

        EventCapacityExceededException capacity = new EventCapacityExceededException(1L, ApplicantTier.STANDARD, 100);
        assertThat(capacity.getErrorCode()).isEqualTo(OverbookingErrorCode.EVENT_CAPACITY_EXCEEDED);
        assertThat(capacity.getMessageArgs()).containsExactly(1L, "STANDARD", 100);
        assertThat(capacity.getMessage()).isEqualTo("Event 1 has reached the STANDARD reservation limit (100).");

        DuplicateReservationException duplicate = new DuplicateReservationException(7L, "Alice");
        assertThat(duplicate.getErrorCode()).isEqualTo(OverbookingErrorCode.DUPLICATE_RESERVATION);
        assertThat(duplicate.getMessageArgs()).containsExactly("Alice", 7L);
        assertThat(duplicate.getMessage()).isEqualTo("Guest 'Alice' already holds a reservation for event 7.");

        OptimisticLockConflictException conflict = new OptimisticLockConflictException(3L, 9L);
        assertThat(conflict.getErrorCode()).isEqualTo(OverbookingErrorCode.OPTIMISTIC_LOCK_CONFLICT);
        assertThat(conflict.getMessageArgs()).containsExactly(3L, 9L);
        assertThat(conflict.getMessage())
                .isEqualTo("Concurrent update detected for event 3 at expected version 9. Retry the reservation.");

        ReservationNotFoundException resNotFound = new ReservationNotFoundException(1L, 55L);
        assertThat(resNotFound.getErrorCode()).isEqualTo(OverbookingErrorCode.RESERVATION_NOT_FOUND);
        assertThat(resNotFound.getMessageArgs()).containsExactly(55L, 1L);
        assertThat(resNotFound.getMessage()).isEqualTo("Reservation 55 was not found for event 1.");

        ReservationAlreadyCancelledException alreadyCancelled = new ReservationAlreadyCancelledException(1L, 55L);
        assertThat(alreadyCancelled.getErrorCode()).isEqualTo(OverbookingErrorCode.RESERVATION_ALREADY_CANCELLED);
        assertThat(alreadyCancelled.getMessageArgs()).containsExactly(55L, 1L);
        assertThat(alreadyCancelled.getMessage()).isEqualTo("Reservation 55 for event 1 is already cancelled.");

        Object[] returnedArgs = duplicate.getMessageArgs();
        returnedArgs[0] = "Mutated";
        assertThat(duplicate.getMessageArgs()).containsExactly("Alice", 7L);

        Object[] sourceArgs = new Object[] {"Original", 99L};
        TestDomainException custom =
                new TestDomainException(OverbookingErrorCode.DUPLICATE_RESERVATION, "fallback", sourceArgs);
        sourceArgs[0] = "MutatedSource";
        assertThat(custom.getMessageArgs()).containsExactly("Original", 99L);

        TestDomainException nullArgs =
                new TestDomainException(OverbookingErrorCode.EVENT_NOT_FOUND, "fallback", (Object[]) null);
        assertThat(nullArgs.getMessageArgs()).isEmpty();

        assertThatNullPointerException()
                .isThrownBy(() -> new TestDomainException(null, "fallback"))
                .withMessageContaining("errorCode");
    }

    private static HttpStatus expectedHttpStatus(OverbookingErrorCode errorCode) {
        return switch (errorCode) {
            case EVENT_NOT_FOUND, RESERVATION_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case VALIDATION_ERROR -> HttpStatus.BAD_REQUEST;
            case EVENT_CAPACITY_EXCEEDED,
                    DUPLICATE_RESERVATION,
                    OPTIMISTIC_LOCK_CONFLICT,
                    RESERVATION_ALREADY_CANCELLED -> HttpStatus.CONFLICT;
        };
    }

    private static Object[] sampleArgs(OverbookingErrorCode errorCode) {
        return switch (errorCode) {
            case EVENT_NOT_FOUND -> new Object[] {9999L};
            case VALIDATION_ERROR -> new Object[] {"guestName: must not be blank"};
            case EVENT_CAPACITY_EXCEEDED -> new Object[] {1L, "STANDARD", 100};
            case DUPLICATE_RESERVATION -> new Object[] {"Alice", 1L};
            case OPTIMISTIC_LOCK_CONFLICT -> new Object[] {1L, 12L};
            case RESERVATION_NOT_FOUND, RESERVATION_ALREADY_CANCELLED -> new Object[] {55L, 1L};
        };
    }

    private static List<String> expectedFormattedFragments(OverbookingErrorCode errorCode) {
        return switch (errorCode) {
            case EVENT_NOT_FOUND -> List.of("9999");
            case VALIDATION_ERROR -> List.of("guestName: must not be blank");
            case EVENT_CAPACITY_EXCEEDED -> List.of("1", "STANDARD", "100");
            case DUPLICATE_RESERVATION -> List.of("Alice", "1");
            case OPTIMISTIC_LOCK_CONFLICT -> List.of("1", "12");
            case RESERVATION_NOT_FOUND, RESERVATION_ALREADY_CANCELLED -> List.of("55", "1");
        };
    }
}
