import { Component, type ErrorInfo, type ReactNode } from "react";
import { Button, Card } from "@/components/ui";

interface Props {
  children: ReactNode;
}
interface State {
  hasError: boolean;
  message: string;
}

export class ErrorBoundary extends Component<Props, State> {
  state: State = { hasError: false, message: "" };

  static getDerivedStateFromError(error: Error): State {
    return { hasError: true, message: error.message || "Unexpected rendering error" };
  }

  componentDidCatch(error: Error, info: ErrorInfo) {
    console.error("UI ErrorBoundary caught:", error, info.componentStack);
  }

  render() {
    if (this.state.hasError) {
      return (
        <div className="flex min-h-screen items-center justify-center bg-canvas p-6">
          <Card className="max-w-md text-center">
            <h1 className="text-lg font-semibold text-white">Something went wrong</h1>
            <p className="mt-2 text-sm text-slate-400">{this.state.message}</p>
            <Button
              className="mt-4"
              onClick={() => {
                this.setState({ hasError: false, message: "" });
                window.location.assign("/overview");
              }}
            >
              Return to Overview
            </Button>
          </Card>
        </div>
      );
    }
    return this.props.children;
  }
}
