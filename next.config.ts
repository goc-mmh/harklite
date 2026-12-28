import type { NextConfig } from "next";

const nextConfig: NextConfig = {
  reactStrictMode: true,
  // Desktop (.exe) build ke liye self-contained server
  output: "standalone",
  // dot-folder (.next) installer mein chhoot jata tha, isliye bina dot ka naam
  distDir: "next-build",
};

export default nextConfig;
