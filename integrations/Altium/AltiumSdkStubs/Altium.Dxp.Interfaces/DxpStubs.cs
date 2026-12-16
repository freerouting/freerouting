namespace DXP
{
    public interface IDxpDocument
    {
        string GetFileName();
    }

    public interface IServerDocumentView
    {
        IDxpDocument GetOwnerDocument();
    }

    public interface IServerDocument
    {
    }

    public interface IClient
    {
        IServerDocumentView GetCurrentView();
    }
}
