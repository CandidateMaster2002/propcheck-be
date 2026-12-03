package com.propchk.be.service;

import com.propchk.be.dto.CreateCityHeadRequest;
import com.propchk.be.dto.CreateSalesRequest;
import com.propchk.be.dto.UserSummary;
import com.propchk.be.entity.Role;
import com.propchk.be.entity.User;
import com.propchk.be.exception.DuplicateEmailException;
import com.propchk.be.repository.UserRepository;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.stream.Collectors;

@Service
public class UserService {

    private final UserRepository userRepository;

    public UserService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    public UserSummary createAdminUser(CreateSalesRequest req) {
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new DuplicateEmailException("Email already exists");
        }

        User user = new User();
        user.setName(req.getName());
        user.setEmail(req.getEmail());
        user.setPassword(req.getPassword());
        user.setRole(Role.ADMIN);
        user.setCity(null);
        user.setCanValidate(true);

        user = userRepository.save(user);
        return mapToSummary(user);
    }

    public UserSummary createSalesUser(CreateSalesRequest req) {
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new DuplicateEmailException("Email already exists");
        }

        User user = new User();
        user.setName(req.getName());
        user.setEmail(req.getEmail());
        user.setPassword(req.getPassword());
        user.setRole(Role.SALES);
        user.setCity(null);
        user.setCanValidate(Boolean.TRUE.equals(req.getCanValidate()));

        user = userRepository.save(user);
        return mapToSummary(user);
    }

    public UserSummary createCityHeadUser(CreateCityHeadRequest req) {
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new DuplicateEmailException("Email already exists");
        }

        User user = new User();
        user.setName(req.getName());
        user.setEmail(req.getEmail());
        user.setPassword(req.getPassword());
        user.setRole(Role.CITY_HEAD);
        user.setCity(req.getCity());
        user.setCanValidate(Boolean.TRUE.equals(req.getCanValidate()));

        user = userRepository.save(user);
        return mapToSummary(user);
    }

    public UserSummary createValidatorUser(CreateSalesRequest req) {
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new DuplicateEmailException("Email already exists");
        }

        User user = new User();
        user.setName(req.getName());
        user.setEmail(req.getEmail());
        user.setPassword(req.getPassword());
        user.setRole(Role.VALIDATOR);
        user.setCity(null);
        user.setCanValidate(true);

        user = userRepository.save(user);
        return mapToSummary(user);
    }

    public UserSummary createOtherUser(CreateSalesRequest req) {
        if (userRepository.existsByEmail(req.getEmail())) {
            throw new DuplicateEmailException("Email already exists");
        }

        User user = new User();
        user.setName(req.getName());
        user.setEmail(req.getEmail());
        user.setPassword(req.getPassword());
        user.setRole(Role.OTHER);
        user.setCity(null);
        user.setCanValidate(Boolean.TRUE.equals(req.getCanValidate()));

        user = userRepository.save(user);
        return mapToSummary(user);
    }

    public List<UserSummary> listUsers(String roleFilter) {
        List<User> users;
        if (roleFilter == null || roleFilter.trim().isEmpty()) {
            users = userRepository.findAll();
        } else {
            Role roleEnum;
            try {
                roleEnum = Role.valueOf(roleFilter.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return List.of();
            }
            users = userRepository.findByRole(roleEnum);
        }

        return users.stream().map(this::mapToSummary).collect(Collectors.toList());
    }

    public void deleteUser(Long id) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("User not found"));
        if (user.getRole() == Role.SUPER_ADMIN) {
            throw new RuntimeException("Cannot delete Super Admin.");
        }
        userRepository.deleteById(id);
    }

    public void updateUser(Long id, com.propchk.be.dto.UpdateUserRequest req) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new RuntimeException("User not found"));

        if (req.getName() != null && !req.getName().trim().isEmpty()) {
            user.setName(req.getName());
        }
        if (req.getEmail() != null && !req.getEmail().trim().isEmpty()) {
            // Check for duplicate email on another user
            userRepository.findByEmail(req.getEmail()).ifPresent(existing -> {
                if (!existing.getId().equals(user.getId())) {
                    throw new DuplicateEmailException("Email already exists");
                }
            });
            user.setEmail(req.getEmail());
        }
        if (req.getCity() != null) {
            user.setCity(req.getCity());
        }
        if (req.getPassword() != null && !req.getPassword().trim().isEmpty()) {
            String hashed = org.mindrot.jbcrypt.BCrypt.hashpw(req.getPassword(), org.mindrot.jbcrypt.BCrypt.gensalt());
            user.setPassword(hashed);
        }
        if (req.getCanValidate() != null) {
            user.setCanValidate(req.getCanValidate());
        }

        userRepository.save(user);
    }

    private UserSummary mapToSummary(User user) {
        boolean hasValidationPower = user.getRole() == Role.SUPER_ADMIN
                || user.getRole() == Role.ADMIN
                || user.getRole() == Role.VALIDATOR
                || Boolean.TRUE.equals(user.getCanValidate());
        return new UserSummary(
                user.getId(),
                user.getName(),
                user.getEmail(),
                user.getRole().name(),
                user.getCity(),
                hasValidationPower
        );
    }
}
