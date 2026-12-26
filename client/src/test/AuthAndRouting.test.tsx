import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { render, screen, waitFor } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { AuthProvider } from "@/features/auth/AuthContext";
import { AuthGuard } from "@/features/auth/AuthGuard";
import { LoginPage } from "@/features/auth/LoginPage";
import { ToastProvider } from "@/components/ui";

describe("Auth flow & route guard", () => {
  beforeEach(() => {
    sessionStorage.clear();
    vi.restoreAllMocks();
  });

  it("redirects unauthenticated user to /login and persists token after live verification", async () => {
    const fetchMock = vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(JSON.stringify([{ provider: "mock", status: "UP", circuitState: "CLOSED" }]), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      })
    );

    const qc = new QueryClient();
    render(
      <QueryClientProvider client={qc}>
        <AuthProvider>
          <ToastProvider>
            <MemoryRouter initialEntries={["/overview"]}>
              <Routes>
                <Route path="/login" element={<LoginPage />} />
                <Route
                  path="/overview"
                  element={
                    <AuthGuard>
                      <div>Protected Overview Content</div>
                    </AuthGuard>
                  }
                />
              </Routes>
            </MemoryRouter>
          </ToastProvider>
        </AuthProvider>
      </QueryClientProvider>
    );

    expect(screen.getByLabelText("Admin Bearer Token")).toBeInTheDocument();

    const user = userEvent.setup();
    await user.type(screen.getByLabelText("Admin Bearer Token"), "valid_admin_token");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    await waitFor(() => {
      expect(screen.getByText("Protected Overview Content")).toBeInTheDocument();
    });
    expect(sessionStorage.getItem("lgk_admin_token")).toBe("valid_admin_token");
    expect(fetchMock).toHaveBeenCalledWith(
      "/admin/health/providers",
      expect.objectContaining({ headers: expect.any(Headers) })
    );
  });

  it("shows error banner and does not store token when admin check returns 401", async () => {
    vi.spyOn(globalThis, "fetch").mockResolvedValueOnce(
      new Response(
        JSON.stringify({ error: { type: "authentication_error", message: "Invalid admin token." } }),
        { status: 401, headers: { "Content-Type": "application/json" } }
      )
    );

    render(
      <AuthProvider>
        <ToastProvider>
          <MemoryRouter initialEntries={["/login"]}>
            <Routes>
              <Route path="/login" element={<LoginPage />} />
            </Routes>
          </MemoryRouter>
        </ToastProvider>
      </AuthProvider>
    );

    const user = userEvent.setup();
    await user.type(screen.getByLabelText("Admin Bearer Token"), "wrong_token");
    await user.click(screen.getByRole("button", { name: /sign in/i }));

    await waitFor(() => {
      expect(screen.getByRole("alert")).toHaveTextContent("Invalid admin token.");
    });
    expect(sessionStorage.getItem("lgk_admin_token")).toBeNull();
  });
});
