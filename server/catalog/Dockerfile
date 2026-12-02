FROM node:22-alpine
WORKDIR /app
COPY package.json ./
RUN npm install --omit=dev
COPY server.js ./
ENV PORT=8792 DATA=/data
EXPOSE 8792
CMD ["node", "server.js"]
