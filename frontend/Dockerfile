# syntax=docker/dockerfile:1

FROM node:22.24.0-alpine AS builder
WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci

COPY index.html tsconfig.json vite.config.ts ./
COPY src ./src
RUN npm run build

FROM nginxinc/nginx-unprivileged:1.27.5-alpine

COPY --from=builder --chown=101:101 /app/dist /usr/share/nginx/html

EXPOSE 8080
