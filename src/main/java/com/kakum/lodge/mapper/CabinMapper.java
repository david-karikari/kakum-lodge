package com.kakum.lodge.mapper;

import com.kakum.lodge.dto.CabinResponse;
import com.kakum.lodge.model.Cabin;

public final class CabinMapper {

    private CabinMapper() {
    }

    public static CabinResponse toResponse(Cabin cabin) {
        return new CabinResponse(cabin.getId(), cabin.getName(), cabin.getSleeps(), cabin.getNightlyRate());
    }
}
