using System.Text;

namespace DXP
{
    public delegate void CommandCallback(IServerDocumentView argContext, StringBuilder argParameters);
    public delegate void GetCommandStateCallback(
        IServerDocumentView argContext,
        StringBuilder argParameters,
        ref bool enabled,
        ref bool isChecked,
        ref bool visible,
        StringBuilder caption,
        StringBuilder imageFile);

    public class CommandLauncher
    {
        public void RegisterCommand(string name, CommandCallback exec, GetCommandStateCallback getState)
        {
        }
    }

    public abstract class ServerModule
    {
        protected object CommandLauncher { get; set; }

        protected ServerModule(string serverName)
        {
        }

        protected virtual IServerDocument NewDocumentInstance(string kind, string fileName) => null;

        protected virtual void InitializeCommands()
        {
        }
    }
}
