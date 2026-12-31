from mcp.server.fastmcp import FastMCP

from hg_mcp.client import HgClient
from hg_mcp.tools import catalog


def build_server() -> FastMCP:
    server = FastMCP("HG SDLC")
    client = HgClient()
    catalog.register(server, client)
    return server


def main() -> None:
    build_server().run(transport="stdio")


if __name__ == "__main__":
    main()
