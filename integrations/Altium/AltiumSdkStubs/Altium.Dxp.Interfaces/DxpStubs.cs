namespace RT_ClientServerInterface
{
    public interface IServerDocument
    {
        string GetFileName();
    }

    public interface IServerDocumentView
    {
        IServerDocument GetOwnerDocument();
    }

    public interface ICommandLauncher
    {
    }

    public interface IClient
    {
        IServerDocumentView GetCurrentView();
    }
}

namespace Basic
{
    public struct TCoordRect
    {
        public int Left;
        public int Bottom;
        public int Right;
        public int Top;
        public int x1;
        public int y1;
        public int x2;
        public int y2;
        public int lx;
        public int ly;
        public int hx;
        public int hy;
    }

    public struct TV7_Layer
    {
        public System.UInt32 ID;
    }
}
