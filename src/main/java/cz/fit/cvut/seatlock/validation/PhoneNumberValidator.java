package cz.fit.cvut.seatlock.validation;

import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import cz.fit.cvut.seatlock.dto.RegisterRequest;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

public class PhoneNumberValidator implements ConstraintValidator<ValidPhoneNumber, RegisterRequest> {
    private static final PhoneNumberUtil PHONE_NUMBERS = PhoneNumberUtil.getInstance();

    @Override
    public boolean isValid(RegisterRequest request, ConstraintValidatorContext context) {
        // Field constraints report missing values and malformed input separately.
        if (request == null || request.countryCode() == null || request.phoneNumber() == null
                || !request.countryCode().matches("\\+?[1-9][0-9]{0,2}")
                || !request.phoneNumber().matches("[0-9]{4,15}")) {
            return true;
        }

        String countryCode = request.countryCode().replace("+", "");
        try {
            var number = PHONE_NUMBERS.parse("+" + countryCode + request.phoneNumber(), "ZZ");
            // Parsing can strip a trunk prefix; validate the exact international number supplied.
            if (number.getCountryCode() == Integer.parseInt(countryCode)
                    && PHONE_NUMBERS.getNationalSignificantNumber(number).equals(request.phoneNumber())
                    && countryCode.length() + request.phoneNumber().length() <= 15
                    && PHONE_NUMBERS.isValidNumber(number)) {
                return true;
            }
        } catch (NumberParseException ignored) {
            // Unknown calling codes and unparseable numbers are validation failures.
        }

        context.disableDefaultConstraintViolation();
        context.buildConstraintViolationWithTemplate(context.getDefaultConstraintMessageTemplate())
                .addPropertyNode("phoneNumber")
                .addConstraintViolation();
        return false;
    }
}
