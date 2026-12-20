using System.Text;
using RT_ClientServerInterface;

namespace DXP
{
    public delegate void CommandProc(IServerDocumentView argContext, StringBuilder argParameters);
    public delegate void GetStateProc(
        IServerDocumentView argContext,
        StringBuilder argParameters,
        ref bool enabled,
        ref bool isChecked,
        ref bool visible,
        StringBuilder caption,
        StringBuilder imageFile);

    public class CommandLauncher : ICommandLauncher
    {
        public void RegisterCommand(string name, CommandProc exec, GetStateProc getState)
        {
        }
    }

    public abstract class ServerModule
    {
        public ICommandLauncher CommandLauncher { get; }

        public ServerModule(string serverName)
        {
        }

        protected virtual IServerDocument NewDocumentInstance(string kind, string fileName) => null;

        protected virtual void InitializeCommands()
        {
        }
    }
}
