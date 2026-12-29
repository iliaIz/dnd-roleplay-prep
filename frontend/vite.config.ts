import path from 'node:path';
import babel from '@rolldown/plugin-babel';
import tailwindcss from '@tailwindcss/vite';
import react, { reactCompilerPreset } from '@vitejs/plugin-react';
import { defineConfig } from 'vite';

const proxyTarget = process.env.VITE_PROXY_TARGET ?? 'http://127.0.0.1:8080';

export default defineConfig({
  plugins: [
    tailwindcss(),
    react(),
    babel({
      presets: [reactCompilerPreset()],
    }),
  ],
  resolve: {
    alias: {
      '@': path.resolve(import.meta.dirname, 'src'),
    },
  },
  server: {
    port: 5173,
    warmup: {
      clientFiles: ['./index.html', './src/main.tsx', './src/router.tsx'],
    },
    proxy: {
      '/api': {
        target: proxyTarget,
        changeOrigin: false,
        xfwd: true,
      },
      '/oauth2': {
        target: proxyTarget,
        changeOrigin: false,
        xfwd: true,
      },
      '/login/oauth2': {
        target: proxyTarget,
        changeOrigin: false,
        xfwd: true,
      },
      '/ws': {
        target: proxyTarget,
        changeOrigin: false,
        ws: true,
        xfwd: true,
      },
    },
  },
});
