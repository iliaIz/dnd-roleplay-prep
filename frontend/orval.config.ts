import { defineConfig } from 'orval';

export default defineConfig({
  api: {
    input: {
      target: './src/api/openapi.json',
    },
    output: {
      mode: 'tags-split',
      client: 'react-query',
      httpClient: 'fetch',
      target: './src/api/generated/endpoints',
      schemas: './src/api/generated/models',
      clean: true,
      override: {
        mutator: {
          path: './src/api/http-client.ts',
          name: 'customFetch',
        },
      },
    },
  },
  zod: {
    input: {
      target: './src/api/openapi.json',
    },
    output: {
      mode: 'tags-split',
      client: 'zod',
      target: './src/api/generated/zod',
      fileExtension: '.zod.ts',
      clean: true,
    },
  },
});
