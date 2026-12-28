package com.dndprep.identity;

import org.jspecify.annotations.Nullable;

public interface CurrentUserProvider {

    @Nullable AuthenticatedUser findCurrentUser();

    AuthenticatedUser requireCurrentUser();
}
