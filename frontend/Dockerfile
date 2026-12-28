# syntax=docker/dockerfile:1.7

# ==============================================================================
# Stage 1: Install Node dependencies (Node >= 22.18 required by Orval v8)
# ==============================================================================
FROM node:24-alpine AS deps
WORKDIR /app

COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm \
    npm ci

# ==============================================================================
# Stage 2: Dev server (Vite 8 HMR inside container)
# ==============================================================================
FROM node:24-alpine AS dev
WORKDIR /app
COPY --from=deps /app/node_modules ./node_modules
COPY . .
EXPOSE 5173
CMD ["npm", "run", "dev", "--", "--host", "0.0.0.0", "--port", "5173"]

# ==============================================================================
# Stage 3: Production static bundle (Vite 8 + Rolldown)
# ==============================================================================
FROM deps AS build
WORKDIR /app
COPY . .
RUN npm run build

# ==============================================================================
# Stage 4: Unprivileged Nginx runtime (no Node.js, ~6-8 MB RAM)
# ==============================================================================
FROM nginx/nginx-unprivileged:alpine AS prod
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=5s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1
