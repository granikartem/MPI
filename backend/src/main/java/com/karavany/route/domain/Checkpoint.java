package com.karavany.route.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.util.UUID;

@Entity
@Table(name = "checkpoint")
public class Checkpoint {

    @Id
    private UUID id;
    private String code;
    private String name;

    /** Координаты условной карты Мохава: 0..100 запад→восток. */
    @Column(name = "map_x")
    private Integer mapX;

    /** Координаты условной карты Мохава: 0..100 север→юг. */
    @Column(name = "map_y")
    private Integer mapY;

    protected Checkpoint() {
    }

    public UUID getId() {
        return id;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public Integer getMapX() {
        return mapX;
    }

    public Integer getMapY() {
        return mapY;
    }
}
