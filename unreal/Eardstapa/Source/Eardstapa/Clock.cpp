#include "Clock.h"

double FClock::Most(TArray<FNoted>& Of, double Now, double Keep)
{
	while (Of.Num() > 1 && Now - Of[0].At > Keep)
	{
		Of.RemoveAt(0);
	}
	double Best = -UE_BIG_NUMBER;
	for (const FNoted& One : Of)
	{
		Best = FMath::Max(Best, One.Value);
	}
	return Best;
}

void FClock::News(double Time, double InRate)
{
	const double Now = FPlatformTime::Seconds();
	InRate = FMath::Max(0.01, InRate);
	if (Last < 0 || Time < Last - 1e-6 || InRate != Rate || Time - Last > 5 * InRate)
	{
		// Another mission or speed, or another moment of a recording
		const bool bStay = InRate != Rate && Time >= Last - 1e-6 && Time - Last < 5 * InRate && Last >= 0;
		Rate = InRate;
		Leads.Empty();
		Waits.Empty();
		Shown = bStay ? Shown : Time;
		Last = Time;
		Lead = Time - Rate * Now;
		Behind = 0.3;
		return;
	}
	if (Time <= Last + 1e-6)
	{
		return;
	}
	Waits.Add({ Now, Now - (Last - Lead) / Rate });
	Leads.Add({ Now, Time - Rate * Now });
	Last = Time;
	Lead = Most(Leads, Now, 1.5);
	Behind = FMath::Clamp(Most(Waits, Now, 3) + 0.01, 0.03, 1.0);
}

double FClock::Present() const
{
	return FMath::Min(Lead + Rate * FPlatformTime::Seconds(), Last + 0.5 * Rate);
}

double FClock::Now(double Seconds)
{
	if (Frame != GFrameCounter)
	{
		Frame = GFrameCounter;
		// Never back, and only a little beyond the last news when the next is late
		const double Wanted = FMath::Min(Lead + Rate * (FPlatformTime::Seconds() - Behind), Last + 0.1 * Rate);
		const double Next = Shown + Rate * Seconds;
		Shown = FMath::Min(FMath::Max(Shown, Next + (Wanted - Next) * (1 - FMath::Exp(-Seconds / 0.4))), FMath::Max(Shown, Last + 0.1 * Rate));
	}
	return Shown;
}
