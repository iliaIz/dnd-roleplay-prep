package com.dndprep.prep;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

@Schema(requiredProperties = {"items", "page", "size", "total"})
public record RoleplayChallengePage(List<RoleplayChallenge> items, int page, int size, int total) {}
