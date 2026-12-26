#include "Vehicle.h"

#include "Components/PointLightComponent.h"
#include "Components/SpotLightComponent.h"
#include "Components/StaticMeshComponent.h"
#include "Clock.h"
#include "Driven.h"
#include "Jet.h"
#include "Parts.h"
#include "Place.h"
#include "Wake.h"

using Parts::Ball;
using Parts::Cube;
using Parts::Drum;
using Parts::Glow;

namespace
{
	const FLinearColor Dark(0.02f, 0.02f, 0.025f);
	const FLinearColor Glass(0.03f, 0.045f, 0.06f);
}

AVehicle::AVehicle()
{
	PrimaryActorTick.bCanEverTick = true;
	RootComponent = CreateDefaultSubobject<USceneComponent>(TEXT("Root"));
	Body = CreateDefaultSubobject<USceneComponent>(TEXT("Body"));
	Body->SetupAttachment(RootComponent);
}

UStaticMeshComponent* AVehicle::Part(const TCHAR* Shape, const FVector& At, const FVector& Metres, const FLinearColor& Colour, const FRotator& Turn)
{
	UStaticMeshComponent* Component = Parts::Add(Body, APlace::Vehicle, Shape, At, Metres, Colour, Turn);
	Component->SetLightingChannels(true, true, false);
	return Component;
}

UStaticMeshComponent* AVehicle::Rod(const FVector& From, const FVector& To, double Thick, const FLinearColor& Colour)
{
	UStaticMeshComponent* Component = Parts::Rod(Body, APlace::Vehicle, From, To, Thick, Colour);
	Component->SetLightingChannels(true, true, false);
	return Component;
}

void AVehicle::Shape(const FString& Kind, const FString& Model)
{
	if (Built == Kind + Model)
	{
		return;
	}
	Built = Kind + Model;
	TArray<USceneComponent*> Old;
	Body->GetChildrenComponents(true, Old);
	for (USceneComponent* One : Old)
	{
		One->DestroyComponent();
	}
	Blades.Empty();
	Lights.Empty();
	Rotors = Helicopter::FTurning();
	Marker = nullptr;
	if (Searchlight)
	{
		Searchlight->DestroyComponent();
		Searchlight = nullptr;
	}
	What = Kind == TEXT("air") ? (Model == TEXT("helicopter") ? FAttitude::Helicopter : Model.StartsWith(TEXT("jet")) ? FAttitude::Jet : FAttitude::Air) : Kind == TEXT("water") ? FAttitude::Water : FAttitude::Ground;
	Attitude.Be(What);
	bCrewed = !Model.IsEmpty() && Model != TEXT("jet-drone");
	if (Wake)
	{
		Wake->Destroy();
		Wake = nullptr;
	}
	if (bCrewed && (What == FAttitude::Water || What == FAttitude::Ground))
	{
		Driven::Outside(Body, What, Lights);
		SetNight(bDark);
	}
	else if (What == FAttitude::Helicopter)
	{
		Helicopter::Outside(Body, Rotors, Lights);
		SetNight(bDark);
	}
	else if (What == FAttitude::Jet)
	{
		(bCrewed ? Jet::Outside : Jet::Uncrewed)(Body, Lights);
		SetNight(bDark);
	}
	else if (What == FAttitude::Air)
	{
		// About the size of an M300
		const FLinearColor Orange(0.9f, 0.3f, 0.03f), Grey(0.12f, 0.12f, 0.13f);
		Part(Cube, FVector(0, 0, 0), FVector(0.42, 0.2, 0.12), Orange);
		Part(Ball, FVector(0, 0, 0.05), FVector(0.46, 0.23, 0.16), Orange);
		Part(Cube, FVector(-0.05, 0, -0.08), FVector(0.24, 0.16, 0.06), Dark); // the battery
		Rod(FVector(0.17, 0, -0.06), FVector(0.17, 0, -0.13), 0.04, Dark);
		Part(Ball, FVector(0.17, 0, -0.16), FVector(0.1), Dark);              // the camera
		Glow(Part(Ball, FVector(0.23, 0, 0.02), FVector(0.06), FLinearColor::White), TEXT("Lamp"), FLinearColor(4, 4, 4));
		for (const double Side : { -1.0, 1.0 })
		{
			for (const double End : { -1.0, 1.0 })
			{
				const FVector Tip(End * 0.32, Side * 0.32, 0.04);
				Rod(FVector(End * 0.13, Side * 0.08, 0.02), Tip, 0.035, Grey);
				Rod(Tip - FVector(0, 0, 0.03), Tip + FVector(0, 0, 0.06), 0.07, Dark);
				UStaticMeshComponent* Blade = Part(Cube, Tip + FVector(0, 0, 0.07), FVector(0.53, 0.045, 0.008), Dark, FRotator(0, 40 * End, 0));
				Blade->SetCastShadow(false);
				Glow(Part(Drum, Tip + FVector(0, 0, 0.07), FVector(0.55, 0.55, 0.004), Dark), TEXT("Rotor"), FLinearColor(0.015f, 0.015f, 0.018f)); // and their blur
				Blades.Insert(Blade, End == Side ? 0 : Blades.Num()); // those across from each other turn the same way
			}
			// What it stands on
			Rod(FVector(0, Side * 0.09, -0.05), FVector(0, Side * 0.17, -0.27), 0.02, Grey);
			Rod(FVector(-0.18, Side * 0.17, -0.27), FVector(0.18, Side * 0.17, -0.27), 0.02, Grey);
			// Far too bright for so small a thing, so that they are seen from afar, as real ones are
			const FLinearColor Red(1, 0.02f, 0.01f), Green(0.02f, 1, 0.15f);
			const FVector Front(0.32, Side * 0.32, -0.01);
			UStaticMeshComponent* Lamp = Part(Ball, Front, FVector(0.07), FLinearColor::White);
			Glow(Lamp, TEXT("Lamp"), (Side < 0 ? Red : Green) * 60);
			UPointLightComponent* Shine = NewObject<UPointLightComponent>(this);
			Shine->SetupAttachment(Body);
			Shine->SetRelativeLocation(Front * 100 + FVector(0, 0, -4));
			Shine->SetIntensityUnits(ELightUnits::Candelas);
			Shine->SetIntensity(0.6f);
			Shine->SetAttenuationRadius(300);
			Shine->SetLightColor(Side < 0 ? Red : Green);
			Shine->SetCastShadows(false);
			Shine->SetLightingChannels(false, true, false); // on vehicles only, and not on the pilot's cockpit
			Shine->RegisterComponent();
			Lights.Append({ Lamp, Shine });
		}
		UStaticMeshComponent* Tail = Part(Ball, FVector(-0.24, 0, 0.02), FVector(0.06), FLinearColor::White);
		Glow(Tail, TEXT("Lamp"), FLinearColor(40, 40, 40));
		Lights.Add(Tail);
		SetNight(bDark);
	}
	else if (What == FAttitude::Water)
	{
		const FLinearColor Red(0.8f, 0.1f, 0.05f), White(0.75f, 0.77f, 0.78f);
		Part(Cube, FVector(-0.65, 0, 0.35), FVector(3.7, 1.9, 0.8), Red);
		Part(Cube, FVector(1.2, 0, 0.35), FVector(1.9 / UE_SQRT_2, 1.9 / UE_SQRT_2, 0.8), Red, FRotator(0, 45, 0)); // half of it is the bow
		Part(Cube, FVector(-0.65, 0, 0.77), FVector(3.5, 1.6, 0.06), White);
		Part(Cube, FVector(-0.5, 0, 1.3), FVector(1.5, 1.3, 1), White);
		Part(Cube, FVector(-0.4, 0, 1.5), FVector(1.36, 1.34, 0.32), Glass);
		Rod(FVector(-0.9, 0, 1.8), FVector(-0.9, 0, 2.9), 0.06, White);
		Glow(Part(Ball, FVector(-0.9, 0, 2.95), FVector(0.14), FLinearColor::White), TEXT("Lamp"), FLinearColor(4, 4, 4));
		Part(Cube, FVector(-2.55, 0, 0.75), FVector(0.35, 0.4, 0.7), Dark); // the motor
	}
	else
	{
		const FLinearColor Yellow(0.8f, 0.55f, 0.04f);
		Part(Cube, FVector(0, 0, 0.62), FVector(5, 1.7, 0.25), Dark);
		Part(Cube, FVector(1.7, 0, 1.4), FVector(1.4, 1.95, 1.35), Yellow);
		Part(Cube, FVector(1.75, 0, 1.68), FVector(1.36, 2, 0.5), Glass);
		Part(Cube, FVector(-0.85, 0, 1.55), FVector(3.4, 2.05, 1.7), FLinearColor(0.62f, 0.63f, 0.62f));
		for (const double Side : { -1.0, 1.0 })
		{
			for (const double X : { 1.65, -0.75, -1.75 })
			{
				Rod(FVector(X, Side * 0.72, 0.45), FVector(X, Side * 1.02, 0.45), 0.9, Dark);
				Rod(FVector(X, Side * 1, 0.45), FVector(X, Side * 1.04, 0.45), 0.4, FLinearColor(0.4f, 0.4f, 0.4f));
			}
			Glow(Part(Ball, FVector(2.4, Side * 0.7, 0.95), FVector(0.18), FLinearColor::White), TEXT("Lamp"), FLinearColor(4, 3.8f, 3.2f));
		}
	}
}

void AVehicle::SetWingman(bool bIs)
{
	if (bIs && !Marker && (What == FAttitude::Air || What == FAttitude::Jet))
	{
		const bool bJet = What == FAttitude::Jet;
		Marker = Part(Ball, bJet ? FVector(-1.2, 0, 0.4) : FVector(-0.08, 0, 0.16), FVector(bJet ? 0.22 : 0.09), FLinearColor::White);
		Glow(Marker, TEXT("Lamp"), FLinearColor(0.6f, 9, 1.8f));
	}
	if (Marker)
	{
		Marker->SetVisibility(bIs);
	}
}

void AVehicle::SetNight(bool bNight)
{
	bDark = bNight;
	Parts::DimRotors(*this, bNight);
	for (USceneComponent* Light : Lights)
	{
		Light->SetVisibility(bNight);
	}
}

void AVehicle::SetSearchlight(double Down)
{
	if (Down > 0 && !Searchlight)
	{
		Searchlight = NewObject<USpotLightComponent>(this);
		Searchlight->SetupAttachment(RootComponent);
		Searchlight->SetRelativeLocation(What == FAttitude::Helicopter ? Helicopter::Camera * 100 : What == FAttitude::Jet ? Jet::Camera * 100 : What == FAttitude::Air ? FVector(17, 0, -30) : FVector(150, 0, 230));
		Searchlight->SetIntensityUnits(ELightUnits::Candelas);
		Searchlight->SetIntensity(6000);
		Searchlight->SetAttenuationRadius(25000);
		Searchlight->SetInnerConeAngle(7);
		Searchlight->SetOuterConeAngle(14);
		Searchlight->SetSourceRadius(4);
		Searchlight->SetLightColor(FLinearColor(1, 0.96f, 0.88f));
		Searchlight->RegisterComponent();
	}
	if (Searchlight)
	{
		Searchlight->SetVisibility(Down > 0);
		Searchlight->SetRelativeRotation(FRotator(-Down, 0, 0));
	}
}

void AVehicle::MoveTo(const FVector& Where, double Yaw, double Height, double Time, const TOptional<double>& Roll)
{
	const FNews Now{ Time, Where, Yaw, Roll, FPlatformTime::Seconds(), Height };
	if (!News.IsEmpty() && Time == News.Last().Time && FVector::Dist(Where, News.Last().At) < 3000)
	{
		// HARIS may have been asked just while it was moving things. What didn't move the first time had still to be moved;
		// what did, and is elsewhere now, is already where it will be at the next moment, which will come by itself
		const bool bMoved = News.Num() > 1 && FVector::Dist(News.Last().At, News.Last(1).At) > 1;
		if (!bMoved || Now.Came - News.Last().Came > 0.5)
		{
			News.Last() = Now;
			if (Foresight)
			{
				Foresight->News(Told(), Time);
			}
		}
		return;
	}
	// The first time, and after a jump such as a new mission or another moment of a recording, it doesn't fly across the place.
	// A recording may also play many times faster, so what is a jump depends on how far it has been going
	const double Far = News.IsEmpty() ? 0 : FVector::Dist(Where, News.Last().At);
	const bool bJump = News.IsEmpty() || Time <= News.Last().Time || Far > FMath::Max(3000.0, 4 * Usual);
	Usual = FMath::Min(Far, 2 * Usual + 1000);
	if (bJump)
	{
		News.Empty();
		Pace = FVector::ZeroVector;
		SetActorLocationAndRotation(Where, FRotator(0, Yaw, 0));
		True = Seen = GetActorTransform();
	}
	News.Add(Now);
	if (Foresight)
	{
		if (bJump)
		{
			Foresight->Begin(What, Told(), Time, Time);
		}
		Foresight->News(Told(), Time);
	}
}

FMotion AVehicle::Told() const
{
	FMotion Motion;
	const FNews& Now = News.Last();
	Motion.At = FVector2D(Now.At);
	Motion.Height = Now.Height;
	Motion.Yaw = Now.Yaw;
	Motion.Bank = Now.Roll.Get(0);
	if (News.Num() > 1)
	{
		const FNews& Was = News.Last(1);
		const double Seconds = FMath::Max(0.01, Now.Time - Was.Time);
		Motion.Going = FVector2D(Now.At - Was.At) / 100 / Seconds;
		Motion.Climb = (Now.Height - Was.Height) / Seconds;
	}
	return Motion;
}

void AVehicle::Steer(const FSticks& Sticks, const Handling::FLimits& Limits)
{
	if (!Foresight && !News.IsEmpty() && Clock)
	{
		Foresight = MakeUnique<FForesight>();
		Foresight->Begin(What, Told(), News.Last().Time, Clock->Present());
	}
	bSteered = Foresight.IsValid();
	if (Foresight)
	{
		Foresight->Hold(Sticks, Limits);
	}
}

void AVehicle::Beside(AVehicle* One)
{
	if (Leader.Get() != One)
	{
		if (Leader.IsValid())
		{
			RemoveTickPrerequisiteActor(Leader.Get());
		}
		Leader = One;
		if (One)
		{
			AddTickPrerequisiteActor(One);
		}
	}
}

void AVehicle::Truly(bool bIs)
{
	SetActorTransform(bIs ? True : Seen);
}

void AVehicle::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);
	const FVector Was = GetActorLocation();
	const double Yaw = GetActorRotation().Yaw;
	TOptional<double> Roll;
	if (!News.IsEmpty() && Clock)
	{
		const double Now = Clock->Now(DeltaSeconds);
		while (News.Num() > 2 && News[1].Time <= Now)
		{
			News.RemoveAt(0);
		}
		// Evenly from one to the next, and a little beyond the last when the next is late
		const FNews &A = News[0], &B = News.Num() > 1 ? News[1] : News[0];
		const double Along = News.Num() > 1 ? FMath::Max(0.0, (Now - A.Time) / (B.Time - A.Time)) : 0;
		SetActorLocationAndRotation(FMath::Lerp(A.At, B.At, Along), FRotator(0, A.Yaw + FMath::FindDeltaAngleDegrees(A.Yaw, B.Yaw) * Along, 0));
		if (B.Roll.IsSet())
		{
			Roll = FMath::Lerp(A.Roll.Get(B.Roll.GetValue()), B.Roll.GetValue(), Along);
		}
		True = GetActorTransform();
		if (Foresight)
		{
			Share = FMath::Clamp(Share + (bSteered ? 1 : -1) * DeltaSeconds / 0.5, 0.0, 1.0);
			if (!bSteered)
			{
				Foresight->Hold(FSticks(), Handling::FLimits());
			}
			const FMotion& Ahead = Foresight->Advance(Clock->Present(), DeltaSeconds, Clock->Speed());
			const double Much = FMath::SmoothStep(0.0, 1.0, Share);
			// A truck or a boat keeps to the ground or the water, as HARIS's height is always 0 there
			const FVector At = Ground.IsValid() ? Ground->Raise(Ahead.At.X, Ahead.At.Y, Ahead.Height, What == FAttitude::Jet) : FVector(Ahead.At, True.GetLocation().Z);
			const double Way = True.Rotator().Yaw;
			SetActorLocationAndRotation(FMath::Lerp(True.GetLocation(), At, Much), FRotator(0, Way + FMath::FindDeltaAngleDegrees(Way, Ahead.Yaw) * Much, 0));
			if (Roll.IsSet())
			{
				Roll = FMath::Lerp(Roll.GetValue(), Ahead.Bank, Much);
			}
			if (Share <= 0)
			{
				Foresight.Reset();
			}
		}
		else if (Leader.IsValid() && Leader->Foresight)
		{
			SetActorLocation(True.GetLocation() + Leader->Seen.GetLocation() - Leader->True.GetLocation());
		}
		Seen = GetActorTransform();
	}
	if (DeltaSeconds > 0)
	{
		const double Fresh = FMath::Min(1.0, DeltaSeconds / 0.1); // without the small jumps of each news
		Pace = FMath::Lerp(Pace, (GetActorLocation() - Was) / DeltaSeconds, Fresh);
		Swing = FMath::Lerp(Swing, FMath::FindDeltaAngleDegrees(Yaw, GetActorRotation().Yaw) / DeltaSeconds, Fresh);
		Attitude.Follow(Pace, GetActorRotation().Yaw, Swing, DeltaSeconds);
		if (Roll.IsSet())
		{
			Attitude.Bank(Roll.GetValue());
		}
		if (What == FAttitude::Ground && Ground.IsValid())
		{
			const FTransform At = GetActorTransform();
			const auto Up = [&](double X, double Y) { const FVector P = At.TransformPosition(FVector(X, Y, 0)); return Ground->GroundAt(P.X, P.Y); };
			const FRotator Now(FMath::RadiansToDegrees(FMath::Atan2(Up(150, 0) - Up(-150, 0), 300)), 0, FMath::RadiansToDegrees(FMath::Atan2(Up(0, -85) - Up(0, 85), 170)));
			Lie = FMath::Lerp(Lie, Now, 1 - FMath::Exp(-DeltaSeconds / 0.12));
		}
		Body->SetRelativeRotation(Lie + Attitude.Lean());
		if (What == FAttitude::Water && bCrewed && Ground.IsValid())
		{
			if (!Wake)
			{
				Wake = GetWorld()->SpawnActor<AWake>();
			}
			Wake->Follow(*this, *Ground, DeltaSeconds);
		}
	}
	for (int32 I = 0; I < Rotors.Parts.Num(); ++I)
	{
		Rotors.Parts[I]->AddLocalRotation(FRotator(0, -Rotors.Fast[I] * Attitude.Spin() * DeltaSeconds, 0));
	}
	for (int32 I = 0; I < Blades.Num(); ++I)
	{
		Blades[I]->AddRelativeRotation(FRotator(0, (I < 2 ? 1 : -1) * Attitude.Spin() * DeltaSeconds, 0));
	}
}

void AVehicle::Stand(const APlace* On)
{
	Ground = On;
}

void AVehicle::EndPlay(const EEndPlayReason::Type Reason)
{
	if (Wake)
	{
		Wake->Destroy();
	}
	Super::EndPlay(Reason);
}
