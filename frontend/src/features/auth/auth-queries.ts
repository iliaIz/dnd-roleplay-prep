import { queryOptions } from '@tanstack/react-query';
import {
  getAuthProviders,
  getCurrentUser,
  getGetAuthProvidersQueryKey,
  getGetCurrentUserQueryKey,
} from '@/api/generated/endpoints';
import { ApiError } from '@/api/http-client';

export const currentUserQueryOptions = queryOptions({
  queryKey: getGetCurrentUserQueryKey(),
  queryFn: async () => {
    try {
      const response = await getCurrentUser();
      return response.status === 200 ? response.data : null;
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        return null;
      }
      throw error;
    }
  },
});

export const authProvidersQueryOptions = queryOptions({
  queryKey: getGetAuthProvidersQueryKey(),
  queryFn: async () => (await getAuthProviders()).data,
  staleTime: 5 * 60_000,
});
