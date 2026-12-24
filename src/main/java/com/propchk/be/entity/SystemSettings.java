package com.propchk.be.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "system_settings")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SystemSettings {

    @Id
    private Long id = 1L;

    @Column(nullable = false)
    private boolean emailAutomationEnabled = true;

    @Column(nullable = false)
    private boolean whatsappAutomationEnabled = false;

    @Column(nullable = false, columnDefinition = "boolean default false")
    private boolean zohoPushEnabled = false;

    private Instant updatedAt;
    private String updatedBy;
}
