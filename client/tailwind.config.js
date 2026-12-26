/** @type {import('tailwindcss').Config} */
export default {
  content: ["./index.html", "./src/**/*.{ts,tsx}"],
  theme: {
    extend: {
      colors: {
        canvas: "#090d1a",
        surface: "#11182c",
        surfaceAlt: "#172038",
        borderSubtle: "#243252",
        brand: {
          DEFAULT: "#4f8cff",
          hover: "#3b7bf5",
          soft: "rgba(79, 140, 255, 0.14)",
        },
      },
      fontFamily: {
        sans: ["Inter", "ui-sans-serif", "system-ui", "-apple-system", "sans-serif"],
        mono: ["ui-monospace", "SFMono-Regular", "Menlo", "Monaco", "Consolas", "monospace"],
      },
    },
  },
  plugins: [],
};
