"""PyInstaller entry point: engine ko bina uvicorn CLI ke chalata hai."""
import os
import uvicorn
from app import app

if __name__ == "__main__":
    uvicorn.run(app, host="127.0.0.1", port=int(os.environ.get("HARKLITE_ENGINE_PORT", "8178")), log_level="info")
