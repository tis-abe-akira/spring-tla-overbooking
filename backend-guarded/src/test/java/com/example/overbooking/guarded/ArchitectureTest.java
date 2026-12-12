package com.example.overbooking.guarded;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.example.overbooking.guarded.exception.DomainException;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.CompositeArchRule;
import com.tngtech.archunit.library.GeneralCodingRules;
import java.net.URI;

@AnalyzeClasses(packages = "com.example.overbooking.guarded", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule noFieldInjection = GeneralCodingRules.NO_CLASSES_SHOULD_USE_FIELD_INJECTION.because(
            "Field injection (@Autowired on fields) hides required dependencies and makes classes harder to test. "
                    + "Fix: convert injected fields to private final fields and initialize them via constructor injection.");

    @ArchTest
    static final ArchRule controllersShouldNotAccessRepositoriesOrJdbcDirectly = noClasses()
            .that()
            .resideInAPackage("..controller..")
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage("..repository..", "org.springframework.jdbc..")
            .because("Controllers in com.example.overbooking.guarded.controller must not bypass transaction "
                    + "boundaries or touch repositories/JdbcClient directly. "
                    + "Fix: remove repository and org.springframework.jdbc imports from the controller and "
                    + "delegate through com.example.overbooking.guarded.service.EventReservationService.");

    @ArchTest
    static final ArchRule transactionalOnlyInServiceLayer = CompositeArchRule.of(methods()
                    .that()
                    .areAnnotatedWith("org.springframework.transaction.annotation.Transactional")
                    .or()
                    .areAnnotatedWith("jakarta.transaction.Transactional")
                    .should()
                    .beDeclaredInClassesThat()
                    .resideInAPackage("..service..")
                    .because("Transaction boundaries are owned exclusively by com.example.overbooking.guarded.service. "
                            + "Fix: remove @Transactional from controllers or repositories and move the transactional "
                            + "use case into com.example.overbooking.guarded.service.EventReservationService "
                            + "or com.example.overbooking.guarded.service.ReservationCommitter."))
            .and(classes()
                    .that()
                    .areAnnotatedWith("org.springframework.transaction.annotation.Transactional")
                    .or()
                    .areAnnotatedWith("jakarta.transaction.Transactional")
                    .should()
                    .resideInAPackage("..service..")
                    .allowEmptyShould(true)
                    .because("Transaction boundaries are owned exclusively by com.example.overbooking.guarded.service. "
                            + "Fix: remove class-level @Transactional outside com.example.overbooking.guarded.service "
                            + "and place transactional methods on com.example.overbooking.guarded.service.EventReservationService "
                            + "or com.example.overbooking.guarded.service.ReservationCommitter."));

    @ArchTest
    static final ArchRule noGenericExceptionsThrown = CompositeArchRule.of(
                    GeneralCodingRules.NO_CLASSES_SHOULD_THROW_GENERIC_EXCEPTIONS.because(
                            "Throwing generic exceptions bypasses structured RFC 9457 error handling. "
                                    + "Fix: throw a concrete subclass of com.example.overbooking.guarded.exception.DomainException "
                                    + "(EventNotFoundException, EventCapacityExceededException, DuplicateReservationException, "
                                    + "or OptimisticLockConflictException) "
                                    + "so com.example.overbooking.guarded.controller.GlobalExceptionHandler maps it to ProblemDetail."))
            .and(
                    noClasses()
                            .that()
                            .resideInAnyPackage("..controller..", "..service..", "..repository..")
                            .should()
                            .dependOnClassesThat()
                            .haveFullyQualifiedName("java.lang.IllegalStateException")
                            .orShould()
                            .dependOnClassesThat()
                            .haveFullyQualifiedName("java.lang.IllegalArgumentException")
                            .because(
                                    "Controller, service, and repository classes must not throw generic IllegalStateException "
                                            + "or IllegalArgumentException. "
                                            + "Fix: throw a concrete subclass of com.example.overbooking.guarded.exception.DomainException "
                                            + "(EventNotFoundException, EventCapacityExceededException, DuplicateReservationException, "
                                            + "or OptimisticLockConflictException) "
                                            + "so com.example.overbooking.guarded.controller.GlobalExceptionHandler maps it to ProblemDetail."));

    @ArchTest
    static final ArchRule errorMetadataCentralizedInErrorCatalog = CompositeArchRule.of(classes()
                    .that()
                    .areAssignableTo(DomainException.class)
                    .should()
                    .resideInAPackage("..exception..")
                    .because("All DomainException subclasses must live in com.example.overbooking.guarded.exception. "
                            + "Fix: move the exception class into com.example.overbooking.guarded.exception, register its error code in "
                            + "com.example.overbooking.guarded.exception.OverbookingErrorCode, and add .title/.detail keys to "
                            + "messages.properties and messages_en.properties."))
            .and(noClasses()
                    .that()
                    .areAssignableTo(DomainException.class)
                    .should()
                    .dependOnClassesThat()
                    .haveFullyQualifiedName("org.springframework.http.HttpStatus")
                    .orShould()
                    .dependOnClassesThat()
                    .haveFullyQualifiedName("java.net.URI")
                    .because("DomainException and its subclasses must not hardcode HttpStatus or problemType URI. "
                            + "Fix: register the error metadata in com.example.overbooking.guarded.exception.OverbookingErrorCode, "
                            + "pass that OverbookingErrorCode constant to super(...), and add .title/.detail keys to "
                            + "messages.properties and messages_en.properties."))
            .and(noClasses()
                    .that()
                    .resideInAPackage("..controller..")
                    .should()
                    .callMethod(URI.class, "create", String.class)
                    .because(
                            "Controllers and exception handlers must not construct ad-hoc RFC 9457 type URIs via URI.create. "
                                    + "Fix: register the error in com.example.overbooking.guarded.exception.OverbookingErrorCode, "
                                    + "read errorCode.problemType(), and add .title/.detail keys to "
                                    + "messages.properties and messages_en.properties."));
}
